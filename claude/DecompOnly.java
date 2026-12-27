// Decompile the measurement functions (functions already built & saved).
// Every emitted line is tagged so log filtering can't drop it.
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.*;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.*;
import ghidra.util.task.TaskMonitor;

public class DecompOnly extends GhidraScript {
    long[] sites = {0x01e21bb6L, 0x01e0ab30L, 0x01e1031cL, 0x01e36718L, 0x01e06522L};
    String[] names = {"SpO2", "BP", "PPG_raw_read", "hr_algo", "sensor_init"};

    public void run() throws Exception {
        DecompInterface di = new DecompInterface();
        boolean ok = di.openProgram(currentProgram);
        println("T| openProgram=" + ok + " funcs=" + currentProgram.getFunctionManager().getFunctionCount());
        for (int i = 0; i < sites.length; i++) {
            Address addr = toAddr(sites[i]);
            try {
                Function f = getFunctionContaining(addr);
                if (f == null) {
                    Instruction ins = getInstructionContaining(addr);
                    Address entry = (ins != null) ? ins.getAddress() : addr;
                    f = createFunction(entry, null);
                }
                println("T| ######## " + names[i] + " site=0x" + Long.toHexString(sites[i])
                        + " func=" + (f != null ? f.getEntryPoint().toString() : "null"));
                if (f == null) continue;
                DecompileResults res = di.decompileFunction(f, 120, TaskMonitor.DUMMY);
                println("T| completed=" + (res != null && res.decompileCompleted())
                        + " err=" + (res != null ? res.getErrorMessage() : "nullres"));
                if (res != null && res.decompileCompleted()) {
                    for (String line : res.getDecompiledFunction().getC().split("\n"))
                        println("C| " + line);
                }
            } catch (Throwable e) {
                println("T| EXC at 0x" + Long.toHexString(sites[i]) + ": " + e);
            }
        }
        di.dispose();
    }
}
