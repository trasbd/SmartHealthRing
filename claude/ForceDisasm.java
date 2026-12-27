// Force linear disassembly of the whole image (resync 2 bytes over bad spots),
// then run analysis to build functions + references, and print coverage + the
// most-referenced functions (candidate shared utilities: frame-builder/CRC/send).
import ghidra.app.script.GhidraScript;
import ghidra.program.model.address.Address;
import ghidra.program.model.listing.*;
import ghidra.program.model.mem.MemoryBlock;
import ghidra.program.model.symbol.ReferenceManager;
import java.util.*;

public class ForceDisasm extends GhidraScript {
    public void run() throws Exception {
        MemoryBlock blk = currentProgram.getMemory().getBlocks()[0];
        Address start = blk.getStart(), end = blk.getEnd();
        Listing lst = currentProgram.getListing();

        Address a = start;
        int runs = 0, skips = 0, guard = 0;
        while (a != null && a.compareTo(end) <= 0) {
            if (guard++ > 4000000) { println("GUARD HIT"); break; }
            Instruction ins = lst.getInstructionAt(a);
            if (ins != null) { a = ins.getMaxAddress().add(1); continue; }
            Data d = lst.getDefinedDataAt(a);
            if (d != null && !d.getDataType().getName().equals("undefined")) {
                a = d.getMaxAddress().add(1); continue;
            }
            disassemble(a);
            ins = lst.getInstructionAt(a);
            if (ins != null) { runs++; a = ins.getMaxAddress().add(1); }
            else { skips++; a = a.add(2); }
        }
        println("disasm runs=" + runs + " resync_skips=" + skips);

        analyzeChanges(currentProgram);

        long ni = 0; for (Instruction i : lst.getInstructions(true)) ni++;
        FunctionManager fm = currentProgram.getFunctionManager();
        ReferenceManager rm = currentProgram.getReferenceManager();
        println("instructions_now=" + ni + " functions_now=" + fm.getFunctionCount());

        List<Function> fns = new ArrayList<>();
        for (Function f : fm.getFunctions(true)) fns.add(f);
        fns.sort((x, y) -> Integer.compare(
                rm.getReferenceCountTo(y.getEntryPoint()),
                rm.getReferenceCountTo(x.getEntryPoint())));
        println("== top 25 functions by caller-count ==");
        int n = 0;
        for (Function f : fns) {
            println(String.format("  %-10s refs=%-4d size=%-5d",
                    f.getEntryPoint(), rm.getReferenceCountTo(f.getEntryPoint()),
                    f.getBody().getNumAddresses()));
            if (++n >= 25) break;
        }
    }
}
