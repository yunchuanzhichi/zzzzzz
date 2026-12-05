package org.example.scau_os_simulation.filesystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 模拟磁盘与 FAT 文件分配表（解决原需求“FAT 占第 0、1 块”算术矛盾）：
 * - 每块 64 字节，共 256 块，总容量 16384 字节 (16 KB)
 * - FAT 每项 1 字节共 256 项 = 256 字节，实际需要 4 块（第 0~3 块）
 * - 根目录从原文档第 2 块顺延至第 4 块
 * - 第 5~254 块为用户文件与子目录数据区（文件独占盘块）
 * - 第 255 块保留作 FAT_EOF (0xFF) 哨兵，避免链尾标记与有效块号二义性
 */
public class FileSystem
{
    public static final int BLOCK_SIZE = 64;
    public static final int TOTAL_BLOCKS = 256;
    public static final int TOTAL_BYTES = BLOCK_SIZE * TOTAL_BLOCKS; // 16384 B

    public static final int FAT_START_BLOCK = 0;
    public static final int FAT_BLOCK_COUNT = 4; // 0..3 块存放 256B FAT 表
    public static final int ROOT_DIR_BLOCK = 4;  // 第 4 块固定存放根目录
    public static final int DATA_START_BLOCK = 5;
    public static final int DATA_END_BLOCK = 254;

    public static final int FAT_FREE = 0;
    public static final int FAT_SYSTEM = 1;
    public static final int FAT_EOF = 255;

    private final byte[][] diskBlocks = new byte[TOTAL_BLOCKS][BLOCK_SIZE];
    private final int[] fat = new int[TOTAL_BLOCKS];
    private final String[] blockOwners = new String[TOTAL_BLOCKS];
    private final List<Partition> partitions = new ArrayList<>();
    private final Path diskFilePath;

    /**
     * 逻辑磁盘分区项（供 fdisk 分区管理使用，逻辑划分数据区 5..254 块）
     */
    public static class Partition
    {
        private final String name;
        private final int startBlock;
        private final int endBlock;
        private boolean active;

        public Partition(String name, int startBlock, int endBlock, boolean active)
        {
            this.name = name;
            this.startBlock = startBlock;
            this.endBlock = endBlock;
            this.active = active;
        }

        public String getName() { return name; }
        public int getStartBlock() { return startBlock; }
        public int getEndBlock() { return endBlock; }
        public boolean isActive() { return active; }
        public void setActive(boolean active) { this.active = active; }
        public int getBlockCount() { return Math.max(0, endBlock - startBlock + 1); }
        public int getByteSize() { return getBlockCount() * BLOCK_SIZE; }
    }

    public FileSystem()
    {
        this(Paths.get("disk"));
    }

    public FileSystem(Path diskFilePath)
    {
        this.diskFilePath = diskFilePath;
        resetPartitionsInternal();
        formatDisk();
    }

    /**
     * 兼容旧签名的构造函数，统一初始化为 256 块 × 64B 的 FAT 磁盘
     */
    public FileSystem(int ignoredLegacySize)
    {
        this();
    }

    /**
     * 格式化模拟磁盘并落盘到 disk 文件
     */
    public synchronized void formatDisk()
    {
        for (int i = 0; i < TOTAL_BLOCKS; i++) {
            Arrays.fill(diskBlocks[i], (byte) 0);
            fat[i] = FAT_FREE;
            blockOwners[i] = "";
        }

        for (int i = FAT_START_BLOCK; i < FAT_START_BLOCK + FAT_BLOCK_COUNT; i++) {
            fat[i] = FAT_SYSTEM;
            blockOwners[i] = "FAT 表 (系统)";
        }

        fat[ROOT_DIR_BLOCK] = FAT_SYSTEM;
        blockOwners[ROOT_DIR_BLOCK] = "根目录 (Root)";

        fat[FAT_EOF] = FAT_EOF;
        blockOwners[FAT_EOF] = "保留 (EOF哨兵)";

        syncFatToBlocks();
        flushToDiskFile();
    }

    /**
     * 按文件字节长度申请独占盘块链，写入数据并更新 FAT
     *
     * @return 起始盘块号；空间不足返回 -1
     */
    public synchronized int allocateChain(byte[] data, String ownerName)
    {
        byte[] safeData = (data == null) ? new byte[0] : data;
        int blocksNeeded = Math.max(1, (safeData.length + BLOCK_SIZE - 1) / BLOCK_SIZE);
        List<Integer> freeBlocks = new ArrayList<>(blocksNeeded);

        for (int i = DATA_START_BLOCK; i <= DATA_END_BLOCK && freeBlocks.size() < blocksNeeded; i++) {
            if (fat[i] == FAT_FREE) {
                freeBlocks.add(i);
            }
        }

        if (freeBlocks.size() < blocksNeeded) {
            return -1;
        }

        String owner = (ownerName == null || ownerName.isEmpty()) ? "未命名" : ownerName;
        for (int idx = 0; idx < freeBlocks.size(); idx++) {
            int blockId = freeBlocks.get(idx);
            int next = (idx + 1 < freeBlocks.size()) ? freeBlocks.get(idx + 1) : FAT_EOF;
            fat[blockId] = next;
            blockOwners[blockId] = owner;

            Arrays.fill(diskBlocks[blockId], (byte) 0);
            int srcOffset = idx * BLOCK_SIZE;
            if (srcOffset < safeData.length) {
                int copyLen = Math.min(BLOCK_SIZE, safeData.length - srcOffset);
                System.arraycopy(safeData, srcOffset, diskBlocks[blockId], 0, copyLen);
            }
        }

        syncFatToBlocks();
        flushToDiskFile();
        return freeBlocks.get(0);
    }

    /**
     * 重分配文件盘块链：先校验空间充足再替换，防止磁盘满时破坏原文件数据
     *
     * @return 新起始盘块号；空间不足返回 -1（原链保持完好）
     */
    public synchronized int reallocateChain(int oldStartBlock, byte[] newData, String ownerName)
    {
        byte[] safeData = (newData == null) ? new byte[0] : newData;
        int newBlocksNeeded = Math.max(1, (safeData.length + BLOCK_SIZE - 1) / BLOCK_SIZE);
        List<Integer> oldChain = getBlockChain(oldStartBlock);

        if (getFreeDataBlocks() + oldChain.size() < newBlocksNeeded) {
            return -1;
        }

        if (!oldChain.isEmpty()) {
            freeChainInternal(oldStartBlock);
        }
        return allocateChain(safeData, ownerName);
    }

    /**
     * 沿 FAT 链释放盘块并清零数据
     */
    public synchronized void freeChain(int startBlock)
    {
        if (freeChainInternal(startBlock)) {
            syncFatToBlocks();
            flushToDiskFile();
        }
    }

    private boolean freeChainInternal(int startBlock)
    {
        if (startBlock < DATA_START_BLOCK || startBlock > DATA_END_BLOCK) {
            return false;
        }
        boolean freedAny = false;
        int current = startBlock;
        int steps = 0;
        while (current >= DATA_START_BLOCK && current <= DATA_END_BLOCK && steps < TOTAL_BLOCKS) {
            int next = fat[current];
            fat[current] = FAT_FREE;
            blockOwners[current] = "";
            Arrays.fill(diskBlocks[current], (byte) 0);
            freedAny = true;
            steps++;
            if (next == FAT_EOF || next == FAT_FREE || next == FAT_SYSTEM) {
                break;
            }
            current = next;
        }
        return freedAny;
    }

    /**
     * 沿 FAT 链从盘块中读取实际字节内容
     */
    public synchronized byte[] readChain(int startBlock, int actualLength)
    {
        if (actualLength <= 0 || startBlock < DATA_START_BLOCK || startBlock > DATA_END_BLOCK) {
            return new byte[0];
        }
        List<Integer> chain = getBlockChain(startBlock);
        byte[] result = new byte[actualLength];
        int copied = 0;
        for (int blockId : chain) {
            if (copied >= actualLength) {
                break;
            }
            int chunk = Math.min(BLOCK_SIZE, actualLength - copied);
            System.arraycopy(diskBlocks[blockId], 0, result, copied, chunk);
            copied += chunk;
        }
        return result;
    }

    /**
     * 获取指定起始盘块对应的完整 FAT 盘块链
     */
    public synchronized List<Integer> getBlockChain(int startBlock)
    {
        List<Integer> chain = new ArrayList<>();
        if (startBlock < DATA_START_BLOCK || startBlock > DATA_END_BLOCK) {
            return chain;
        }
        int current = startBlock;
        int steps = 0;
        while (current >= DATA_START_BLOCK && current <= DATA_END_BLOCK && steps < TOTAL_BLOCKS) {
            if (fat[current] == FAT_FREE) {
                break;
            }
            chain.add(current);
            int next = fat[current];
            steps++;
            if (next == FAT_EOF || next == FAT_FREE || next == FAT_SYSTEM) {
                break;
            }
            current = next;
        }
        return chain;
    }

    private void syncFatToBlocks()
    {
        for (int i = 0; i < TOTAL_BLOCKS; i++) {
            int blockIdx = i / BLOCK_SIZE; // 0..3
            int offset = i % BLOCK_SIZE;
            diskBlocks[blockIdx][offset] = (byte) (fat[i] & 0xFF);
        }
    }

    private void flushToDiskFile()
    {
        if (diskFilePath == null) {
            return;
        }
        byte[] flat = new byte[TOTAL_BYTES];
        for (int b = 0; b < TOTAL_BLOCKS; b++) {
            System.arraycopy(diskBlocks[b], 0, flat, b * BLOCK_SIZE, BLOCK_SIZE);
        }
        try {
            Path parent = diskFilePath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(diskFilePath, flat);
        } catch (IOException e) {
            System.err.println("写入模拟磁盘文件失败 (" + diskFilePath + "): " + e.getMessage());
        }
    }

    public int getBlockSize()
    {
        return BLOCK_SIZE;
    }

    public int getTotalBlocks()
    {
        return TOTAL_BLOCKS;
    }

    public synchronized int getUsedBlocks()
    {
        int used = 0;
        for (int i = 0; i < TOTAL_BLOCKS; i++) {
            if (fat[i] != FAT_FREE) {
                used++;
            }
        }
        return used;
    }

    public synchronized int getFreeDataBlocks()
    {
        int free = 0;
        for (int i = DATA_START_BLOCK; i <= DATA_END_BLOCK; i++) {
            if (fat[i] == FAT_FREE) {
                free++;
            }
        }
        return free;
    }

    /**
     * 获取总容量（字节，16384 B）
     */
    public int getTotalSize()
    {
        return TOTAL_BYTES;
    }

    /**
     * 获取已使用容量（按独占盘块计，字节）
     */
    public synchronized int getUsedSize()
    {
        return getUsedBlocks() * BLOCK_SIZE;
    }

    public synchronized int[] getFatSnapshot()
    {
        return Arrays.copyOf(fat, fat.length);
    }

    public synchronized String[] getBlockOwnersSnapshot()
    {
        return Arrays.copyOf(blockOwners, blockOwners.length);
    }

    /**
     * 向指定固定系统盘块（如根目录第 4 块）写入目录项表并落盘
     */
    public synchronized void writeFixedBlock(int blockId, byte[] data)
    {
        if (blockId < 0 || blockId >= TOTAL_BLOCKS) {
            return;
        }
        Arrays.fill(diskBlocks[blockId], (byte) 0);
        if (data != null && data.length > 0) {
            int copyLen = Math.min(BLOCK_SIZE, data.length);
            System.arraycopy(data, 0, diskBlocks[blockId], 0, copyLen);
        }
        flushToDiskFile();
    }

    /**
     * 读取指定盘块原始 64 字节内容副本
     */
    public synchronized byte[] readBlock(int blockId)
    {
        if (blockId < 0 || blockId >= TOTAL_BLOCKS) {
            return new byte[0];
        }
        return Arrays.copyOf(diskBlocks[blockId], BLOCK_SIZE);
    }

    public synchronized void updateChainOwner(int startBlock, String newOwner)
    {
        String owner = (newOwner == null || newOwner.isEmpty()) ? "未命名" : newOwner;
        for (int blockId : getBlockChain(startBlock)) {
            blockOwners[blockId] = owner;
        }
    }

    public synchronized boolean hasAllocatedDataBlocks()
    {
        for (int i = DATA_START_BLOCK; i <= DATA_END_BLOCK; i++) {
            if (fat[i] != FAT_FREE) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<Partition> getPartitions()
    {
        List<Partition> copy = new ArrayList<>(partitions.size());
        for (Partition p : partitions) {
            copy.add(new Partition(p.getName(), p.getStartBlock(), p.getEndBlock(), p.isActive()));
        }
        return copy;
    }

    public synchronized String resetPartitions()
    {
        if (partitions.size() > 1 && hasAllocatedDataBlocks()) {
            return "数据区非空，请先执行 format 格式化后再重置分区";
        }
        resetPartitionsInternal();
        return null;
    }

    public synchronized String splitPartitions(int primaryBlocks)
    {
        if (hasAllocatedDataBlocks()) {
            return "数据区非空，请先执行 format 格式化后再重新分区";
        }
        int totalDataBlocks = DATA_END_BLOCK - DATA_START_BLOCK + 1; // 250 块
        if (primaryBlocks <= 0 || primaryBlocks >= totalDataBlocks) {
            return "主分区 C: 块数必须在 1 ~ " + (totalDataBlocks - 1) + " 之间（当前数据区共 " + totalDataBlocks + " 块）";
        }
        partitions.clear();
        int cEnd = DATA_START_BLOCK + primaryBlocks - 1;
        partitions.add(new Partition("C:", DATA_START_BLOCK, cEnd, true));
        partitions.add(new Partition("D:", cEnd + 1, DATA_END_BLOCK, false));
        return null;
    }

    public synchronized boolean setActivePartition(String driveName)
    {
        if (driveName == null || driveName.trim().isEmpty()) {
            return false;
        }
        String normalized = driveName.trim().toUpperCase();
        if (!normalized.endsWith(":")) {
            normalized += ":";
        }
        Partition target = null;
        for (Partition p : partitions) {
            if (p.getName().equalsIgnoreCase(normalized)) {
                target = p;
                break;
            }
        }
        if (target == null) {
            return false;
        }
        for (Partition p : partitions) {
            p.setActive(p == target);
        }
        return true;
    }

    private void resetPartitionsInternal()
    {
        partitions.clear();
        partitions.add(new Partition("C:", DATA_START_BLOCK, DATA_END_BLOCK, true));
    }

    public Path getDiskFilePath()
    {
        return diskFilePath;
    }
}
