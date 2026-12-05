package org.example.scau_os_simulation.filesystem;

import java.nio.charset.StandardCharsets;

/**
 * 8 字节目录项 (FCB) 二进制结构：
 * - [0..2] 3 字节：文件名 / 目录名（ASCII，不足补 0）
 * - [3]    1 字节：扩展名（单字符 ASCII，如 'e'，目录及无扩展名文件为 0）
 * - [4]    1 字节：文件属性位（只读/系统/普通文件/目录/可执行）
 * - [5]    1 字节：起始盘块号（0..254）
 * - [6..7] 2 字节：文件长度（大端无符号 16 位整数，字节为单位）
 */
public class FCB {
    public static final int FCB_SIZE = 8;
    public static final int MAX_NAME_BYTES = 3;
    public static final int MAX_EXT_BYTES = 1;
    public static final int ROOT_MAX_ENTRIES = FileSystem.BLOCK_SIZE / FCB_SIZE; // 64 / 8 = 8 项

    public static final byte ATTR_READ_ONLY = 0x01;
    public static final byte ATTR_SYSTEM = 0x02;
    public static final byte ATTR_FILE = 0x04;
    public static final byte ATTR_DIRECTORY = 0x08;
    public static final byte ATTR_EXEC = 0x10;

    private final String name;
    private final String ext;
    private final byte attribute;
    private final int startBlock;
    private final int length;

    public FCB(String name, String ext, byte attribute, int startBlock, int length) {
        this.name = name == null ? "" : name;
        this.ext = ext == null ? "" : ext;
        this.attribute = attribute;
        this.startBlock = startBlock;
        this.length = Math.max(0, Math.min(0xFFFF, length));
    }

    public String getName() {
        return name;
    }

    public String getExt() {
        return ext;
    }

    public byte getAttribute() {
        return attribute;
    }

    public int getStartBlock() {
        return startBlock;
    }

    public int getLength() {
        return length;
    }

    public String getFullName() {
        return ext.isEmpty() ? name : (name + "." + ext);
    }

    public byte[] toBytes() {
        byte[] bytes = new byte[FCB_SIZE];
        byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nameBytes, 0, bytes, 0, Math.min(MAX_NAME_BYTES, nameBytes.length));

        if (!ext.isEmpty()) {
            byte[] extBytes = ext.getBytes(StandardCharsets.US_ASCII);
            if (extBytes.length > 0) {
                bytes[3] = extBytes[0];
            }
        }

        bytes[4] = attribute;
        bytes[5] = (byte) (startBlock & 0xFF);
        bytes[6] = (byte) ((length >> 8) & 0xFF);
        bytes[7] = (byte) (length & 0xFF);
        return bytes;
    }

    public static FCB fromBytes(byte[] buf, int offset) {
        if (buf == null || offset < 0 || offset + FCB_SIZE > buf.length) {
            return null;
        }
        if (buf[offset] == 0) {
            return null;
        }
        int nameLen = 0;
        while (nameLen < MAX_NAME_BYTES && buf[offset + nameLen] != 0) {
            nameLen++;
        }
        String name = new String(buf, offset, nameLen, StandardCharsets.US_ASCII);
        String ext = buf[offset + 3] == 0
                ? ""
                : new String(new byte[]{buf[offset + 3]}, StandardCharsets.US_ASCII);
        byte attr = buf[offset + 4];
        int startBlock = buf[offset + 5] & 0xFF;
        int length = ((buf[offset + 6] & 0xFF) << 8) | (buf[offset + 7] & 0xFF);
        return new FCB(name, ext, attr, startBlock, length);
    }

    public static FCB fromNode(Object node) {
        if (node instanceof File f) {
            String[] parts = splitName(f.getName());
            return new FCB(parts[0], parts[1], f.getAttribute(), f.getStartBlock(), f.getActualLength());
        }
        if (node instanceof Directory d) {
            String name = d.getName();
            if (name.length() > MAX_NAME_BYTES) {
                name = name.substring(0, MAX_NAME_BYTES);
            }
            return new FCB(name, "", d.getAttribute(), d.getStartBlock(), d.getChildren().size() * FCB_SIZE);
        }
        throw new IllegalArgumentException("未知目录项节点类型: " + node);
    }

    public static String[] splitName(String fullName) {
        if (fullName == null) {
            return new String[]{"", ""};
        }
        int dotIdx = fullName.indexOf('.');
        if (dotIdx < 0) {
            String base = fullName.length() > MAX_NAME_BYTES ? fullName.substring(0, MAX_NAME_BYTES) : fullName;
            return new String[]{base, ""};
        }
        String base = fullName.substring(0, dotIdx);
        String ext = fullName.substring(dotIdx + 1);
        if (base.length() > MAX_NAME_BYTES) {
            base = base.substring(0, MAX_NAME_BYTES);
        }
        if (ext.length() > MAX_EXT_BYTES) {
            ext = ext.substring(0, MAX_EXT_BYTES);
        }
        return new String[]{base, ext};
    }

    public static String validateFileName(String fullName) {
        if (fullName == null || fullName.isEmpty()) {
            return "文件名不能为空";
        }
        if (!isValidAsciiToken(fullName)) {
            return "文件名仅支持不含空格与斜杠的 ASCII 可见字符: " + fullName;
        }
        int firstDot = fullName.indexOf('.');
        int lastDot = fullName.lastIndexOf('.');
        if (firstDot != lastDot) {
            return "文件名最多只能包含一个 '.' 分隔符: " + fullName;
        }
        if (firstDot < 0) {
            if (fullName.length() > MAX_NAME_BYTES) {
                return "文件名主体不得超过 3 个字符 (8B FCB 限制): " + fullName;
            }
            return null;
        }
        String base = fullName.substring(0, firstDot);
        String ext = fullName.substring(firstDot + 1);
        if (base.isEmpty() || base.length() > MAX_NAME_BYTES) {
            return "文件名主体长度需为 1~3 个字符 (8B FCB 限制): " + fullName;
        }
        if (ext.length() != MAX_EXT_BYTES) {
            return "扩展名长度需为 1 个字符 (8B FCB 限制，如 .e/.t): " + fullName;
        }
        return null;
    }

    public static String validateDirectoryName(String dirName) {
        if (dirName == null || dirName.isEmpty()) {
            return "目录名不能为空";
        }
        if (!isValidAsciiToken(dirName) || dirName.contains(".")) {
            return "目录名不能包含空格、斜杠或 '.' 字符: " + dirName;
        }
        if (dirName.length() > MAX_NAME_BYTES) {
            return "目录名长度不得超过 3 个字符 (8B FCB 限制): " + dirName;
        }
        return null;
    }

    private static boolean isValidAsciiToken(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c >= 0x7F || c == '/' || c == '\\') {
                return false;
            }
        }
        return true;
    }

    public static String formatAttributes(byte attr) {
        StringBuilder sb = new StringBuilder();
        if ((attr & ATTR_DIRECTORY) != 0) sb.append('D');
        if ((attr & ATTR_FILE) != 0) sb.append('F');
        if ((attr & ATTR_EXEC) != 0) sb.append('E');
        if ((attr & ATTR_SYSTEM) != 0) sb.append('S');
        if ((attr & ATTR_READ_ONLY) != 0) sb.append('R');
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
