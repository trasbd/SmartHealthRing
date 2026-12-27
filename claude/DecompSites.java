// Force-disassemble the decoded app, build functions, then decompile the functions
// at the measurement string-reference sites.
import ghidra.app.script.GhidraScript;
import ghidra.app.decompiler.*;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.*;
import ghidra.program.model.mem.MemoryBlock;

public class DecompSites extends GhidraScript {
    // ref-site runtime addresses (where the string pointer is loaded)
    long[] sites = {
        0x01e21bb6L, // SpO2  (No:%d Rv:%d SpO2:%d)
        0x01e0ab30L, // BP    (bp:%d/%d hr:%d)
        0x01e1031cL, // PPG raw read (ppg G:%d,%d,%d, IR:...)
        0x01e36718L, // hr algo
        0x01e06522L  // PPG not found (sensor init)
    };

    public void run() throws Exception {
        MemoryBlock blk = currentProgram.getMemory().getBlocks()[0];
        Address start = blk.getStart(), end = blk.getEnd();
        Listing lst = currentProgram.getListing();

        // force linear disassembly with 2-byte resync
        Address a = start; int guard = 0;
        while (a != null && a.compareTo(end) <= 0) {
            if (guard++ > 4000000) break;
            Instruction ins = lst.getInstructionAt(a);
            if (ins != null) { a = ins.getMaxAddress().add(1); continue; }
            disassemble(a);
            ins = lst.getInstructionAt(a);
            a = (ins != null) ? ins.getMaxAddress().add(1) : a.add(2);
        }
        analyzeChanges(currentProgram);
        println("functions=" + currentProgram.getFunctionManager().getFunctionCount());

        DecompInterface di = new DecompInterface();
        di.openProgram(currentProgram);

        for (long s : sites) {
            Address addr = toAddr(s);
            Function f = getFunctionContaining(addr);
            if (f == null) {
                Instruction ins = lst.getInstructionContaining(addr);
                Address entry = (ins != null) ? ins.getAddress() : addr;
                f = createFunction(entry, null);
            }
            println("\n################ site 0x" + Long.toHexString(s)
                    + "  function=" + (f != null ? f.getEntryPoint() : "null") + " ################");
            if (f == null) { println("(could not create function)"); continue; }
            DecompileResults res = di.decompileFunction(f, 90, monitor);
            if (res != null && res.decompileCompleted()) {
                println(res.getDecompiledFunction().getC());
            } else {
                println("(decompile failed: " + (res != null ? res.getErrorMessage() : "null") + ")");
            }
        }
        di.dispose();
    }
}
