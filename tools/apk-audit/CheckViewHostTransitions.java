import java.io.File;
import java.util.HashSet;
import java.util.Set;
import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;

/** Check the final host APK, since plain JVM tests do not run the Android class visitor. */
class CheckViewHostTransitions {
    public static void main(String[] args) throws Exception {
        var dex = DexFileFactory.loadDexContainer(new File(args[0]), Opcodes.getDefault());
        Set<String> required = Set.of("playTransition", "forceToEnd");
        Set<String> checked = new HashSet<>();
        for (String entry : dex.getDexEntryNames()) {
            for (var type : dex.getEntry(entry).getDexFile().getClasses()) {
                if (!type.getType().equals("Landroidx/transition/Transition;")) continue;
                for (var method : type.getMethods()) {
                    if (!required.contains(method.getName())) continue;
                    for (var op : method.getImplementation().getInstructions()) {
                        if (!(op instanceof ReferenceInstruction ref)
                                || !(ref.getReference() instanceof MethodReference call)
                                || !call.getName().equals("equals")) continue;
                        if (call.getDefiningClass().equals("Landroid/view/WindowId;")) {
                            throw new AssertionError("Unsafe WindowId.equals in " + method.getName());
                        }
                        if (call.getDefiningClass().equals("Ljava/util/Objects;")) checked.add(method.getName());
                    }
                }
            }
        }
        if (!checked.equals(required)) throw new AssertionError("Missing null-safe comparison, found " + checked);
        System.out.println("ViewHost transitions PASS " + checked);
    }
}
