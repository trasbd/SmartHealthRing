// Ghidra headless recon of the imported ble_app_ota body.
// Prints base, function/instruction counts, most-referenced functions (shared
// utilities like the frame-builder / CRC / send routine), and defined strings.
import ghidra.app.script.GhidraScript;
import ghidra.program.model.listing.*;
import ghidra.program.model.address.Address;
import ghidra.program.model.symbol.ReferenceManager;
import java.util.*;

public class JlRecon extends GhidraScript {
    public void run() throws Exception {
        Listing listing = currentProgram.getListing();
        FunctionManager fm = currentProgram.getFunctionManager();
        ReferenceManager rm = currentProgram.getReferenceManager();

        println("base=" + currentProgram.getImageBase()
                + "  size=" + currentProgram.getMemory().getSize());
        println("functions=" + fm.getFunctionCount());

        long ninsn = 0;
        for (Instruction i : listing.getInstructions(true)) { ninsn++; }
        println("instructions=" + ninsn);

        // most-referenced functions = candidate shared utilities
        List<Function> fns = new ArrayList<>();
        for (Function f : fm.getFunctions(true)) fns.add(f);
        fns.sort((a, b) -> Integer.compare(
                rm.getReferenceCountTo(b.getEntryPoint()),
                rm.getReferenceCountTo(a.getEntryPoint())));
        println("\n== top 30 functions by caller-count ==");
        int n = 0;
        for (Function f : fns) {
            int refs = rm.getReferenceCountTo(f.getEntryPoint());
            long len = f.getBody().getNumAddresses();
            println(String.format("  %-10s refs=%-4d size=%-5d %s",
                    f.getEntryPoint().toString(), refs, len, f.getName()));
            if (++n >= 30) break;
        }

        // defined strings
        println("\n== defined strings (first 80) ==");
        int s = 0;
        for (Data d : listing.getDefinedData(true)) {
            Object v = d.getValue();
            if (v instanceof String) {
                String str = ((String) v).trim();
                if (str.length() >= 3) {
                    println("  " + d.getAddress() + ": " + str);
                    if (++s >= 80) break;
                }
            }
        }
        println("string_count_shown=" + s);
    }
}
