// Remove the mid-function entries created earlier, then decompile the REAL
// auto-analyzed function that spans each ref site.
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.*;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.*;
import ghidra.util.task.TaskMonitor;

public class DecompReal extends GhidraScript {
    long[] sites = {0x01e21bb6L, 0x01e0ab30L, 0x01e1031cL, 0x01e36718L};
    String[] names = {"SpO2", "BP", "PPG_raw_read", "hr_algo"};

    public void run() throws Exception {
        DecompInterface di = new DecompInterface();
        di.openProgram(currentProgram);
        for (int i = 0; i < sites.length; i++) {
            Address addr = toAddr(sites[i]);
            Function mine = getFunctionAt(addr);
            if (mine != null) { removeFunction(mine); }
            Function f = getFunctionContaining(addr);
            println("T| ######## " + names[i] + " site=0x" + Long.toHexString(sites[i])
                    + " func=" + (f != null ? f.getEntryPoint() + " size=" + f.getBody().getNumAddresses() : "null"));
            if (f == null) continue;
            DecompileResults res = di.decompileFunction(f, 120, TaskMonitor.DUMMY);
            if (res != null && res.decompileCompleted()) {
                for (String line : res.getDecompiledFunction().getC().split("\n"))
                    println("C| " + line);
            } else {
                println("T| decompile failed: " + (res != null ? res.getErrorMessage() : "null"));
            }
        }
        di.dispose();
    }
}
