package pl.rynasiewicz.mutationtesting.pit;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.pitest.mutationtest.engine.MutationDetails;
import org.objectweb.asm.tree.FieldInsnNode;

/**
 * Which mutants a `call` rule covers: the INVOKE of a matching call and the instructions that
 * compute its receiver and arguments, found by a backward slice over a method's bytecode. The
 * operand stack is simulated once per method in code order, each stack value carrying the set of
 * instructions that produced it (transitively: an add carries both operands' producers), so
 * `audit.log(a + b*c)` covers the add and the multiply. Conditional jumps that choose between
 * operands (`x > 0 ? a : b`, `a && b`) are covered with the producers of their conditions. An
 * operand computed in an earlier statement and passed through a local variable is not followed.
 *
 * <p>PIT counts every node of a method's instruction list (labels, line numbers and frames
 * included) and numbers a mutant with the count after its instruction, so a mutant's instruction
 * index is one more than the instruction's position in {@link MethodNode#instructions}.
 */
final class CallSlices {
  private static final int MAX_SUPER_DEPTH = 16;

  private final ControllerRun.ClassBytes bytes;
  private final Map<String, ClassNode> classes = new HashMap<>();
  private final Map<String, String[]> supers = new HashMap<>();
  private final Map<String, Analysis> analyses = new HashMap<>();
  private final Map<String, BitSet> slices = new HashMap<>();
  private final Set<String> failed = new HashSet<>();

  CallSlices(ControllerRun.ClassBytes bytes) {
    this.bytes = bytes;
  }

  /** Classes or methods that could not be analysed, as `class#method`, for the caller to report. */
  synchronized Set<String> failures() {
    return new HashSet<>(failed);
  }

  /** Whether [rule], a `call` rule, covers [d]: the mutator filter accepts it and an index is in the slice. */
  synchronized boolean matches(IgnoreRules.Rule rule, MutationDetails d) {
    if (!rule.isCall()) return false;
    String mutator = d.getMutator();
    if (!rule.mutatorOk(mutator.substring(mutator.lastIndexOf('.') + 1))) return false;
    String className = d.getClassName().asJavaName();
    String method = d.getId().getLocation().getMethodName() + d.getId().getLocation().getMethodDesc();
    Analysis analysis = analysis(className, method);
    if (analysis == null) return false;
    BitSet slice = slices.computeIfAbsent(className + "#" + method + "#" + rule.index, k -> analysis.slice(rule));
    for (int index : d.getId().getIndexes()) {
      if (slice.get(index - 1)) return true;
    }
    return false;
  }

  /** Whether [className] holds an INVOKE matching [rule], in any method (a rule with none is stale). */
  synchronized boolean hasInvoke(IgnoreRules.Rule rule, String className) {
    ClassNode node = classNode(className);
    if (node == null) return false;
    for (MethodNode m : node.methods) {
      Analysis a = analysis(className, m.name + m.desc);
      if (a != null && !a.slice(rule).isEmpty()) return true;
    }
    return false;
  }

  private Analysis analysis(String className, String method) {
    String key = className + "#" + method;
    if (analyses.containsKey(key)) return analyses.get(key);
    Analysis result = null;
    ClassNode node = classNode(className);
    if (node != null) {
      for (MethodNode m : node.methods) {
        if ((m.name + m.desc).equals(method)) {
          try {
            result = new Analysis(m);
          } catch (RuntimeException e) {
            failed.add(className + "#" + method);
          }
        }
      }
    }
    analyses.put(key, result);
    return result;
  }

  private ClassNode classNode(String className) {
    if (classes.containsKey(className)) return classes.get(className);
    ClassNode node = null;
    try {
      byte[] data = bytes.get(className);
      if (data != null) {
        node = new ClassNode();
        new ClassReader(data).accept(node, 0);
      }
    } catch (IOException | RuntimeException e) {
      node = null;
      failed.add(className);
    }
    classes.put(className, node);
    return node;
  }

  /** The superclass and interfaces of [className] (dotted), or none when its bytes are unknown. */
  private String[] superTypes(String className) {
    return supers.computeIfAbsent(className, name -> {
      try {
        byte[] data = bytes.get(name);
        if (data == null) return new String[0];
        ClassReader reader = new ClassReader(data);
        List<String> out = new ArrayList<>();
        if (reader.getSuperName() != null) out.add(reader.getSuperName().replace('/', '.'));
        for (String i : reader.getInterfaces()) out.add(i.replace('/', '.'));
        return out.toArray(new String[0]);
      } catch (IOException | RuntimeException e) {
        return new String[0];
      }
    });
  }

  /** Whether the call's owner (dotted), or a type it extends or implements, matches the rule target. */
  private boolean ownerMatches(IgnoreRules.Rule rule, String owner) {
    if (!rule.hasCallTarget()) return true;
    Deque<String> queue = new ArrayDeque<>();
    Set<String> seen = new HashSet<>();
    queue.add(owner);
    for (int depth = 0; !queue.isEmpty() && seen.size() < MAX_SUPER_DEPTH * 4; depth++) {
      String name = queue.poll();
      if (!seen.add(name)) continue;
      if (rule.callTargetMatches(name)) return true;
      if (depth < MAX_SUPER_DEPTH) queue.addAll(List.of(superTypes(name)));
    }
    return false;
  }

  /** A stack value: the instructions that produced it, and whether it takes two slots. */
  private static final class Value {
    final BitSet produced;
    final boolean wide;

    Value(BitSet produced, boolean wide) {
      this.produced = produced;
      this.wide = wide;
    }
  }

  /** The simulated method: the slice of each INVOKE and the conditional jumps. */
  private final class Analysis {
    private final AbstractInsnNode[] nodes;
    private final Map<LabelNode, Integer> labelIndex = new IdentityHashMap<>();
    private final Map<Integer, BitSet> invokeSlices = new HashMap<>();
    private final Map<Integer, MethodInsnNode> invokes = new HashMap<>();
    private final Map<Integer, BitSet> jumpInputs = new HashMap<>();
    private final Map<Integer, Integer> jumpTargets = new HashMap<>();

    Analysis(MethodNode method) {
      nodes = method.instructions.toArray();
      for (int i = 0; i < nodes.length; i++) {
        if (nodes[i] instanceof LabelNode) labelIndex.put((LabelNode) nodes[i], i);
      }
      simulate(method);
    }

    private void simulate(MethodNode method) {
      Map<LabelNode, List<Value>> pending = new IdentityHashMap<>();
      for (TryCatchBlockNode t : method.tryCatchBlocks) {
        merge(pending, t.handler, new ArrayList<>(List.of(new Value(new BitSet(), false))));
      }
      List<Value> stack = new ArrayList<>();
      for (int i = 0; i < nodes.length; i++) {
        AbstractInsnNode node = nodes[i];
        if (node instanceof LabelNode) {
          List<Value> incoming = pending.remove(node);
          if (stack == null) stack = incoming == null ? new ArrayList<>() : incoming;
          else if (incoming != null) stack = mergeStacks(stack, incoming);
          continue;
        }
        if (stack == null || node.getOpcode() < 0) continue;
        stack = step(node, i, stack, pending);
      }
    }

    /** Applies [node] at [index] to [stack]; null when control does not continue to the next node. */
    private List<Value> step(AbstractInsnNode node, int index, List<Value> stack, Map<LabelNode, List<Value>> pending) {
      int op = node.getOpcode();
      switch (op) {
        case Opcodes.NOP:
        case Opcodes.IINC:
          return stack;
        case Opcodes.ACONST_NULL:
        case Opcodes.BIPUSH:
        case Opcodes.SIPUSH:
        case Opcodes.ILOAD:
        case Opcodes.FLOAD:
        case Opcodes.ALOAD:
        case Opcodes.NEW:
          return push(stack, produce(index, false));
        case Opcodes.LCONST_0:
        case Opcodes.LCONST_1:
        case Opcodes.DCONST_0:
        case Opcodes.DCONST_1:
        case Opcodes.LLOAD:
        case Opcodes.DLOAD:
          return push(stack, produce(index, true));
        case Opcodes.LDC: {
          Object c = ((LdcInsnNode) node).cst;
          return push(stack, produce(index, c instanceof Long || c instanceof Double));
        }
        case Opcodes.IALOAD:
        case Opcodes.FALOAD:
        case Opcodes.AALOAD:
        case Opcodes.BALOAD:
        case Opcodes.CALOAD:
        case Opcodes.SALOAD:
          return compute(stack, index, 2, false);
        case Opcodes.LALOAD:
        case Opcodes.DALOAD:
          return compute(stack, index, 2, true);
        case Opcodes.ISTORE:
        case Opcodes.FSTORE:
        case Opcodes.ASTORE:
        case Opcodes.LSTORE:
        case Opcodes.DSTORE:
        case Opcodes.POP:
        case Opcodes.PUTSTATIC:
        case Opcodes.MONITORENTER:
        case Opcodes.MONITOREXIT:
          return discard(stack, 1);
        case Opcodes.IASTORE:
        case Opcodes.LASTORE:
        case Opcodes.FASTORE:
        case Opcodes.DASTORE:
        case Opcodes.AASTORE:
        case Opcodes.BASTORE:
        case Opcodes.CASTORE:
        case Opcodes.SASTORE:
          return discard(stack, 3);
        case Opcodes.PUTFIELD:
          return discard(stack, 2);
        case Opcodes.POP2: {
          Value top = pop(stack);
          if (!top.wide) pop(stack);
          return stack;
        }
        case Opcodes.DUP: {
          Value v = pop(stack);
          stack.add(v);
          stack.add(v);
          return stack;
        }
        case Opcodes.DUP_X1: {
          Value v1 = pop(stack);
          Value v2 = pop(stack);
          return pushAll(stack, v1, v2, v1);
        }
        case Opcodes.DUP_X2: {
          Value v1 = pop(stack);
          Value v2 = pop(stack);
          if (v2.wide) return pushAll(stack, v1, v2, v1);
          Value v3 = pop(stack);
          return pushAll(stack, v1, v3, v2, v1);
        }
        case Opcodes.DUP2: {
          Value v1 = pop(stack);
          if (v1.wide) return pushAll(stack, v1, v1);
          Value v2 = pop(stack);
          return pushAll(stack, v2, v1, v2, v1);
        }
        case Opcodes.DUP2_X1: {
          Value v1 = pop(stack);
          if (v1.wide) {
            Value v2 = pop(stack);
            return pushAll(stack, v1, v2, v1);
          }
          Value v2 = pop(stack);
          Value v3 = pop(stack);
          return pushAll(stack, v2, v1, v3, v2, v1);
        }
        case Opcodes.DUP2_X2: {
          Value v1 = pop(stack);
          if (v1.wide) {
            Value v2 = pop(stack);
            if (v2.wide) return pushAll(stack, v1, v2, v1);
            Value v3 = pop(stack);
            return pushAll(stack, v1, v3, v2, v1);
          }
          Value v2 = pop(stack);
          Value v3 = pop(stack);
          if (v3.wide) return pushAll(stack, v2, v1, v3, v2, v1);
          Value v4 = pop(stack);
          return pushAll(stack, v2, v1, v4, v3, v2, v1);
        }
        case Opcodes.SWAP: {
          Value v1 = pop(stack);
          Value v2 = pop(stack);
          return pushAll(stack, v1, v2);
        }
        case Opcodes.INEG:
        case Opcodes.FNEG:
        case Opcodes.L2I:
        case Opcodes.L2F:
        case Opcodes.F2I:
        case Opcodes.D2I:
        case Opcodes.D2F:
        case Opcodes.I2B:
        case Opcodes.I2C:
        case Opcodes.I2S:
        case Opcodes.I2F:
        case Opcodes.ARRAYLENGTH:
        case Opcodes.NEWARRAY:
        case Opcodes.ANEWARRAY:
        case Opcodes.CHECKCAST:
        case Opcodes.INSTANCEOF:
          return compute(stack, index, 1, false);
        case Opcodes.LNEG:
        case Opcodes.DNEG:
        case Opcodes.I2L:
        case Opcodes.I2D:
        case Opcodes.L2D:
        case Opcodes.F2L:
        case Opcodes.F2D:
        case Opcodes.D2L:
          return compute(stack, index, 1, true);
        case Opcodes.LCMP:
        case Opcodes.FCMPL:
        case Opcodes.FCMPG:
        case Opcodes.DCMPL:
        case Opcodes.DCMPG:
          return compute(stack, index, 2, false);
        case Opcodes.GOTO: {
          record(pending, ((JumpInsnNode) node).label, stack);
          return null;
        }
        case Opcodes.JSR:
        case Opcodes.RET:
          throw new IllegalStateException("jsr/ret are not supported");
        case Opcodes.TABLESWITCH: {
          TableSwitchInsnNode s = (TableSwitchInsnNode) node;
          discard(stack, 1);
          record(pending, s.dflt, stack);
          for (LabelNode l : s.labels) record(pending, l, stack);
          return null;
        }
        case Opcodes.LOOKUPSWITCH: {
          LookupSwitchInsnNode s = (LookupSwitchInsnNode) node;
          discard(stack, 1);
          record(pending, s.dflt, stack);
          for (LabelNode l : s.labels) record(pending, l, stack);
          return null;
        }
        case Opcodes.IRETURN:
        case Opcodes.LRETURN:
        case Opcodes.FRETURN:
        case Opcodes.DRETURN:
        case Opcodes.ARETURN:
        case Opcodes.ATHROW:
          discard(stack, 1);
          return null;
        case Opcodes.RETURN:
          return null;
        case Opcodes.GETSTATIC:
          return push(stack, produce(index, wide(((FieldInsnNode) node).desc)));
        case Opcodes.GETFIELD:
          return compute(stack, index, 1, wide(((FieldInsnNode) node).desc));
        case Opcodes.INVOKEVIRTUAL:
        case Opcodes.INVOKESPECIAL:
        case Opcodes.INVOKESTATIC:
        case Opcodes.INVOKEINTERFACE: {
          MethodInsnNode m = (MethodInsnNode) node;
          int consumed = Type.getArgumentTypes(m.desc).length + (op == Opcodes.INVOKESTATIC ? 0 : 1);
          return invoke(stack, index, consumed, m.desc, m, op == Opcodes.INVOKESPECIAL && m.name.equals("<init>"));
        }
        case Opcodes.INVOKEDYNAMIC: {
          InvokeDynamicInsnNode d = (InvokeDynamicInsnNode) node;
          return invoke(stack, index, Type.getArgumentTypes(d.desc).length, d.desc, null, false);
        }
        case Opcodes.MULTIANEWARRAY:
          return compute(stack, index, ((MultiANewArrayInsnNode) node).dims, false);
        case Opcodes.IFNULL:
        case Opcodes.IFNONNULL:
        case Opcodes.IFEQ:
        case Opcodes.IFNE:
        case Opcodes.IFLT:
        case Opcodes.IFGE:
        case Opcodes.IFGT:
        case Opcodes.IFLE:
          return conditional(stack, index, 1, (JumpInsnNode) node, pending);
        default:
          break;
      }
      if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5 || op >= Opcodes.FCONST_0 && op <= Opcodes.FCONST_2) {
        return push(stack, produce(index, false));
      }
      if (op >= Opcodes.IF_ICMPEQ && op <= Opcodes.IF_ACMPNE) {
        return conditional(stack, index, 2, (JumpInsnNode) node, pending);
      }
      if (op >= Opcodes.IADD && op <= Opcodes.DREM || op >= Opcodes.IAND && op <= Opcodes.LXOR) {
        return compute(stack, index, 2, binaryWide(op));
      }
      if (op >= Opcodes.ISHL && op <= Opcodes.LUSHR) {
        return compute(stack, index, 2, (op - Opcodes.ISHL) % 2 == 1);
      }
      throw new IllegalStateException("unsupported opcode " + op);
    }

    private boolean binaryWide(int op) {
      if (op >= Opcodes.IAND) return (op - Opcodes.IAND) % 2 == 1;
      return (op - Opcodes.IADD) % 4 == 1 || (op - Opcodes.IADD) % 4 == 3;
    }

    private boolean wide(String desc) {
      return desc.equals("J") || desc.equals("D");
    }

    private Value produce(int index, boolean wide) {
      BitSet b = new BitSet();
      b.set(index);
      return new Value(b, wide);
    }

    private List<Value> push(List<Value> stack, Value v) {
      stack.add(v);
      return stack;
    }

    private List<Value> pushAll(List<Value> stack, Value... values) {
      for (Value v : values) stack.add(v);
      return stack;
    }

    private Value pop(List<Value> stack) {
      if (stack.isEmpty()) throw new IllegalStateException("operand stack underflow");
      return stack.remove(stack.size() - 1);
    }

    private List<Value> discard(List<Value> stack, int count) {
      for (int i = 0; i < count; i++) pop(stack);
      return stack;
    }

    /** Pops [count] values and pushes one produced by [index] and all of them. */
    private List<Value> compute(List<Value> stack, int index, int count, boolean wide) {
      Value result = produce(index, wide);
      for (int i = 0; i < count; i++) result.produced.or(pop(stack).produced);
      stack.add(result);
      return stack;
    }

    private List<Value> invoke(List<Value> stack, int index, int consumed, String desc, MethodInsnNode call, boolean init) {
      BitSet inputs = new BitSet();
      inputs.set(index);
      Value receiver = null;
      for (int i = 0; i < consumed; i++) {
        Value v = pop(stack);
        inputs.or(v.produced);
        receiver = v;
      }
      if (call != null) {
        invokes.put(index, call);
        invokeSlices.put(index, (BitSet) inputs.clone());
      }
      Type ret = Type.getReturnType(desc);
      if (init && receiver != null) {
        // The constructor's arguments also computed the object left on the stack by NEW and DUP.
        for (Value v : stack) if (v == receiver) v.produced.or(inputs);
      }
      if (ret.getSort() != Type.VOID) {
        Value result = new Value(inputs, ret.getSize() == 2);
        stack.add(result);
      }
      return stack;
    }

    private List<Value> conditional(List<Value> stack, int index, int count, JumpInsnNode jump, Map<LabelNode, List<Value>> pending) {
      BitSet inputs = new BitSet();
      inputs.set(index);
      for (int i = 0; i < count; i++) inputs.or(pop(stack).produced);
      jumpInputs.put(index, inputs);
      jumpTargets.put(index, labelIndex.get(jump.label));
      record(pending, jump.label, stack);
      return stack;
    }

    private void record(Map<LabelNode, List<Value>> pending, LabelNode target, List<Value> stack) {
      merge(pending, target, new ArrayList<>(stack));
    }

    private void merge(Map<LabelNode, List<Value>> pending, LabelNode target, List<Value> stack) {
      List<Value> existing = pending.get(target);
      pending.put(target, existing == null ? stack : mergeStacks(existing, stack));
    }

    /** Element-wise union; the shorter height wins if the two disagree (never for verified code). */
    private List<Value> mergeStacks(List<Value> a, List<Value> b) {
      int n = Math.min(a.size(), b.size());
      List<Value> out = new ArrayList<>(n);
      for (int i = 0; i < n; i++) {
        Value x = a.get(i);
        Value y = b.get(i);
        if (x == y) {
          out.add(x);
        } else {
          BitSet union = (BitSet) x.produced.clone();
          union.or(y.produced);
          out.add(new Value(union, x.wide));
        }
      }
      return out;
    }

    /** The instruction indexes [rule] covers in this method. */
    BitSet slice(IgnoreRules.Rule rule) {
      BitSet all = new BitSet();
      for (Map.Entry<Integer, MethodInsnNode> e : invokes.entrySet()) {
        MethodInsnNode call = e.getValue();
        if (!rule.callMethodMatches(call.name) || !ownerMatches(rule, call.owner.replace('/', '.'))) continue;
        int p = e.getKey();
        BitSet s = (BitSet) invokeSlices.get(p).clone();
        boolean changed = true;
        while (changed) {
          changed = false;
          for (Map.Entry<Integer, Integer> j : jumpTargets.entrySet()) {
            int at = j.getKey();
            Integer target = j.getValue();
            if (s.get(at) || target == null || at >= p || target <= at || target > p) continue;
            int first = s.nextSetBit(at + 1);
            if (first >= 0 && first <= target) {
              s.or(jumpInputs.get(at));
              changed = true;
            }
          }
        }
        all.or(s);
      }
      return all;
    }
  }
}
