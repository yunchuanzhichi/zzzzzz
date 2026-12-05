package org.example.scau_os_simulation.process;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 可执行文件模型 - 编译并存储 1 字节定长指令码
 * 编码规范（每条指令占 1 字节）：
 * - 0x00..0x7F (0xxxxxxx) : x=N（N 为 0..127）
 * - 0x80..0xAF (10ddtttt) : !DT（dd: A=0, B=1, C=2; tttt: 1..9 一位整数时间）
 * - 0xC0                  : x++
 * - 0xC1                  : x--
 * - 0xD0..0xD5            : wait/signal(mutex/empty/full) 同步扩展指令
 * - 0xFF                  : end
 */
public class Executable
{
    public static final byte OP_INC = (byte) 0xC0;
    public static final byte OP_DEC = (byte) 0xC1;
    public static final byte OP_WAIT_MUTEX = (byte) 0xD0;
    public static final byte OP_WAIT_EMPTY = (byte) 0xD1;
    public static final byte OP_WAIT_FULL = (byte) 0xD2;
    public static final byte OP_SIGNAL_MUTEX = (byte) 0xD3;
    public static final byte OP_SIGNAL_EMPTY = (byte) 0xD4;
    public static final byte OP_SIGNAL_FULL = (byte) 0xD5;
    public static final byte OP_END = (byte) 0xFF;

    private byte[] bytecode = new byte[0];

    public Executable()
    {
    }

    public Executable(List<String> lines)
    {
        setInstructions(lines);
    }

    public static Executable fromBytecode(byte[] code)
    {
        Executable exec = new Executable();
        exec.bytecode = (code == null) ? new byte[0] : Arrays.copyOf(code, code.length);
        return exec;
    }

    /**
     * 编译指令文本列表并写入当前 Executable 字节码
     */
    protected void setInstructions(List<String> lines)
    {
        this.bytecode = compile(lines);
    }

    /**
     * 获取 1 字节/条 的编译后机器码副本
     */
    public byte[] getBytecode()
    {
        return Arrays.copyOf(bytecode, bytecode.length);
    }

    /**
     * 按 PC 取指并反汇编为可读指令字符串
     */
    public String fetch(int pc)
    {
        if (pc < 0 || pc >= bytecode.length) {
            return "end";
        }
        return decodeInstruction(bytecode[pc]);
    }

    /**
     * 指令条数（同时等于占用字节数）
     */
    public int length()
    {
        return bytecode.length;
    }

    /**
     * 编译文本内容（按行解析）为 1 字节指令序列
     */
    public static byte[] compileText(String text)
    {
        if (text == null || text.isEmpty()) {
            return new byte[0];
        }
        return compile(Arrays.asList(text.split("\\r?\\n")));
    }

    /**
     * 将指令列表编译为 1 字节定长字节码数组
     */
    public static byte[] compile(List<String> lines)
    {
        if (lines == null || lines.isEmpty()) {
            return new byte[0];
        }
        List<Byte> encoded = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            String raw = lines.get(i);
            if (raw == null) {
                continue;
            }
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                encoded.add(encodeInstruction(trimmed));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 行指令编译失败: " + ex.getMessage(), ex);
            }
        }
        byte[] result = new byte[encoded.size()];
        for (int i = 0; i < encoded.size(); i++) {
            result[i] = encoded.get(i);
        }
        return result;
    }

    /**
     * 将单条汇编指令编码为 1 字节操作码
     */
    public static byte encodeInstruction(String raw)
    {
        if (raw == null) {
            throw new IllegalArgumentException("空指令");
        }
        String instr = raw.trim();
        if ("end".equalsIgnoreCase(instr)) {
            return OP_END;
        }
        if (instr.matches("[a-zA-Z]\\+\\+")) {
            return OP_INC;
        }
        if (instr.matches("[a-zA-Z]--")) {
            return OP_DEC;
        }
        if (instr.matches("[a-zA-Z]=\\d{1,3}")) {
            int val = Integer.parseInt(instr.substring(2));
            if (val < 0 || val > 127) {
                throw new IllegalArgumentException("赋值范围超限（单字节指令要求 0~127）: " + instr);
            }
            return (byte) (val & 0x7F);
        }
        if (instr.startsWith("!")) {
            if (!instr.matches("![ABC][1-9]")) {
                throw new IllegalArgumentException("设备指令必须符合 !??（设备 A/B/C + 1 位整数时间 1..9）: " + instr);
            }
            int dev = switch (instr.charAt(1)) {
                case 'A' -> 0;
                case 'B' -> 1;
                case 'C' -> 2;
                default -> throw new IllegalArgumentException("不支持的设备类型: " + instr);
            };
            int time = instr.charAt(2) - '0';
            return (byte) (0x80 | (dev << 4) | (time & 0x0F));
        }
        return switch (instr) {
            case "wait(mutex)" -> OP_WAIT_MUTEX;
            case "wait(empty)" -> OP_WAIT_EMPTY;
            case "wait(full)" -> OP_WAIT_FULL;
            case "signal(mutex)" -> OP_SIGNAL_MUTEX;
            case "signal(empty)" -> OP_SIGNAL_EMPTY;
            case "signal(full)" -> OP_SIGNAL_FULL;
            default -> throw new IllegalArgumentException("未识别的可执行指令: " + instr);
        };
    }

    /**
     * 将 1 字节操作码解码（反汇编）为指令字符串
     */
    public static String decodeInstruction(byte opcode)
    {
        int u = opcode & 0xFF;
        if ((u & 0x80) == 0) {
            return "x=" + u;
        }
        if ((u & 0xC0) == 0x80) {
            int dev = (u >> 4) & 0x03;
            int time = u & 0x0F;
            char devChar = switch (dev) {
                case 0 -> 'A';
                case 1 -> 'B';
                case 2 -> 'C';
                default -> 'A';
            };
            if (time < 1 || time > 9) {
                time = 1;
            }
            return "!" + devChar + time;
        }
        return switch ((byte) u) {
            case OP_INC -> "x++";
            case OP_DEC -> "x--";
            case OP_WAIT_MUTEX -> "wait(mutex)";
            case OP_WAIT_EMPTY -> "wait(empty)";
            case OP_WAIT_FULL -> "wait(full)";
            case OP_SIGNAL_MUTEX -> "signal(mutex)";
            case OP_SIGNAL_EMPTY -> "signal(empty)";
            case OP_SIGNAL_FULL -> "signal(full)";
            case OP_END -> "end";
            default -> "end";
        };
    }

    public static List<String> disassemble(byte[] code)
    {
        if (code == null || code.length == 0) {
            return new ArrayList<>();
        }
        List<String> lines = new ArrayList<>(code.length);
        for (byte b : code) {
            lines.add(decodeInstruction(b));
        }
        return lines;
    }

    public static String disassembleToText(byte[] code)
    {
        return String.join("\n", disassemble(code));
    }
}
