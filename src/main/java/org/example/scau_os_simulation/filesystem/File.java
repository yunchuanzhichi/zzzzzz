package org.example.scau_os_simulation.filesystem;

import java.util.Arrays;

/**
 * 文件类 - 模拟文件系统中的文件节点
 */
public class File {
    private String name;
    private String type;
    private byte attribute;
    private byte[] content;
    private int size;
    private int actualLength; // 实际内容长度
    private int startBlock = -1; // FAT 起始盘块号（-1 表示尚未分配）

    public File(String name, int size) {
        this.name = name;
        int safeSize = Math.max(0, size);
        this.size = safeSize;
        this.content = new byte[safeSize];
        this.actualLength = 0;
        this.type = extractType(name);
        this.attribute = defaultAttribute(this.type);
    }

    public File(String name, byte[] content) {
        this.name = name;
        this.content = content == null ? new byte[0] : Arrays.copyOf(content, content.length);
        this.size = this.content.length;
        this.actualLength = this.content.length;
        this.type = extractType(name);
        this.attribute = defaultAttribute(this.type);
    }

    private byte defaultAttribute(String ext) {
        return "e".equalsIgnoreCase(ext) ? (byte) (FCB.ATTR_FILE | FCB.ATTR_EXEC) : FCB.ATTR_FILE;
    }

    private String extractType(String name) {
        int dotIndex = name.lastIndexOf('.');
        return (dotIndex > 0 && dotIndex < name.length() - 1) ? name.substring(dotIndex + 1) : "";
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
        this.type = extractType(name);
        if ("e".equalsIgnoreCase(this.type)) {
            this.attribute |= FCB.ATTR_EXEC;
        } else {
            this.attribute &= ~FCB.ATTR_EXEC;
        }
    }

    public byte[] getContent() {
        return content;
    }

    public int getSize() {
        return size;
    }

    public int getActualLength() {
        return actualLength;
    }

    public int getStartBlock() {
        return startBlock;
    }

    public void setStartBlock(int startBlock) {
        this.startBlock = startBlock;
    }

    public void setAllocatedSize(int allocatedSize) {
        this.size = allocatedSize;
    }

    public String getType() {
        return type;
    }

    public byte getAttribute() {
        return attribute;
    }

    public void setAttribute(byte attribute) {
        this.attribute = attribute;
    }

    public boolean isExecutable() {
        return (attribute & FCB.ATTR_EXEC) != 0 || "e".equalsIgnoreCase(type);
    }

    public FCB toFcb() {
        return FCB.fromNode(this);
    }

    @Override
    public String toString() {
        return name + (type.isEmpty() ? "" : " (" + type + ")");
    }



    /**
     * 设置文件内容缓存（磁盘占用由 setAllocatedSize 按 FAT 盘块数维护，不擅自修改 size）
     */
    public void setContent(byte[] newContent) {
        if (newContent == null) {
            this.content = new byte[0];
            this.actualLength = 0;
            return;
        }
        this.content = Arrays.copyOf(newContent, newContent.length);
        this.actualLength = newContent.length;
    }



}