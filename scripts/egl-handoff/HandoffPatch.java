import java.nio.file.*;
import org.objectweb.asm.*;
public class HandoffPatch {
 public static void main(String[] args) throws Exception {
  Path path=Paths.get(args[0]);
  ClassReader reader=new ClassReader(Files.readAllBytes(path));
  ClassWriter writer=new ClassWriter(0);
  int[] count={0}, releases={0};
  reader.accept(new ClassVisitor(Opcodes.ASM8,writer) {
   public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions) {
    return new MethodVisitor(Opcodes.ASM8,super.visitMethod(access,name,desc,sig,exceptions)) {
     public void visitInsn(int opcode) {
      if(name.equals("release") && opcode==Opcodes.RETURN) {releases[0]++;super.visitMethodInsn(Opcodes.INVOKESTATIC,"com/maastudio/app/HandoffDiagnostic","flush","()V",false);}
      super.visitInsn(opcode);
     }
     public void visitMethodInsn(int opcode,String owner,String method,String descriptor,boolean iface) {
      if(name.equals("renderFrameToOutputSurface") && (method.equals("eglPresentationTimeANDROID") || method.equals("eglSwapBuffers"))) {
       count[0]++;
       super.visitMethodInsn(opcode,"com/maastudio/app/HandoffDiagnostic",method,descriptor,false);
      } else super.visitMethodInsn(opcode,owner,method,descriptor,iface);
     }
    };
   }
  },0);
  if(count[0]!=2 || releases[0]!=1) throw new IllegalStateException("Expected two EGL hooks and one release hook, got "+count[0]+"/"+releases[0]);
  Files.write(path,writer.toByteArray());
 }
}
