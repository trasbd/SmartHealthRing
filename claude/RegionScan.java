// Classify every reference target by memory region to see what this image reaches:
// in-image code/data vs RAM vs out-of-image code (0x0210xxxx) vs MMIO/peripherals.
// High-count out-of-image addresses are shared functions or hardware registers.
import ghidra.app.script.GhidraScript;
import ghidra.program.model.address.Address;
import ghidra.program.model.symbol.*;
import java.util.*;

public class RegionScan extends GhidraScript {
    public void run() throws Exception {
        long IMG_LO = 0x01e00000L, IMG_HI = 0x01e10938L;
        ReferenceManager rm = currentProgram.getReferenceManager();
        Address min = currentProgram.getMinAddress();

        long inImg = 0, ram = 0, extCode = 0, other = 0, total = 0;
        Map<Long, Integer> extCount = new HashMap<>();

        ReferenceIterator it = rm.getReferenceIterator(min);
        while (it.hasNext()) {
            Reference r = it.next();
            Address to = r.getToAddress();
            if (to == null || !to.getAddressSpace().isMemorySpace()) continue;
            long a = to.getOffset();
            total++;
            if (a >= IMG_LO && a < IMG_HI) { inImg++; continue; }
            if (a < 0x00100000L) { ram++; }
            else if (a >= 0x02000000L && a < 0x02200000L) { extCode++; }
            else { other++; }
            extCount.merge(a, 1, Integer::sum);
        }
        println("total_refs=" + total);
        println(String.format("in_image=%d  ram(<0x100000)=%d  extCode(0x0200_0000-0x0220_0000)=%d  other=%d",
                inImg, ram, extCode, other));

        List<Map.Entry<Long, Integer>> top = new ArrayList<>(extCount.entrySet());
        top.sort((x, y) -> Integer.compare(y.getValue(), x.getValue()));
        println("\n== top 45 out-of-image target addresses by ref-count ==");
        int n = 0;
        for (Map.Entry<Long, Integer> e : top) {
            println(String.format("  0x%08x  x%d", e.getKey(), e.getValue()));
            if (++n >= 45) break;
        }
    }
}
