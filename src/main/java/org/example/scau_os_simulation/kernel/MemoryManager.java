package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.memory.Memory;
import org.example.scau_os_simulation.memory.MemoryBlock;

import java.util.ArrayList;
import java.util.List;

/**
 * 内存管理器（MemoryManager）
 * 核心职责：
 * 1. 使用自维护双向链表模拟 512B 用户区内存空间分配表（按物理地址有序）
 * 2. 基于“首次适应（First Fit）”算法完成动态分区拆分与释放时的相邻空闲分区合并
 * 3. 提供内存碎片整理功能，压缩已分配块并同步搬移 512B 用户区数组中的指令字节
 * 4. 统计内存核心指标（使用率、碎片率、最大空闲块等），支撑 UI 展示
 */
public class MemoryManager
{
    /**
     * 链表分区节点：描述 512B 用户区中一段连续物理分区的状态（空闲或已分配）
     */
    public static class PartitionNode
    {
        private int startAddress;
        private int size;
        private boolean free;
        private MemoryBlock allocatedBlock;
        private PartitionNode prev;
        private PartitionNode next;

        PartitionNode(int startAddress, int size, boolean free, MemoryBlock allocatedBlock)
        {
            this.startAddress = startAddress;
            this.size = size;
            this.free = free;
            this.allocatedBlock = allocatedBlock;
        }

        public int getStartAddress() { return startAddress; }
        public int getSize() { return size; }
        public boolean isFree() { return free; }
        public MemoryBlock getAllocatedBlock() { return allocatedBlock; }
    }

    // 物理内存模型（512 字节用户区数组）
    private final Memory memory;
    // 内存空间分配表链表头尾指针（全程覆盖 [0, memory.getSize())）
    private PartitionNode head;
    private PartitionNode tail;

    /**
     * 构造函数 - 初始化内存管理器，链表初始为整块空闲分区 [0, size)
     * @param memory 物理内存模型实例（提供用户区总容量等基础信息）
     */
    public MemoryManager(Memory memory)
    {
        this.memory = memory;
        if (memory != null && memory.getSize() > 0) {
            PartitionNode initial = new PartitionNode(0, memory.getSize(), true, null);
            this.head = initial;
            this.tail = initial;
        }
    }

    /**
     * 获取物理内存模型实例
     * @return 物理内存对象
     */
    public Memory getMemory()
    {
        return memory;
    }

    /**
     * 获取完整内存分区链表快照（包含空闲分区与已分配分区）
     */
    public synchronized List<PartitionNode> getPartitionTable()
    {
        List<PartitionNode> list = new ArrayList<>();
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            list.add(new PartitionNode(cur.startAddress, cur.size, cur.free, cur.allocatedBlock));
        }
        return list;
    }

    /**
     * 获取已分配内存块列表（按链表物理地址顺序返回防御性副本）
     * @return 已分配内存块的副本列表
     */
    public synchronized List<MemoryBlock> getAllocatedBlocks()
    {
        List<MemoryBlock> list = new ArrayList<>();
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            if (!cur.free && cur.allocatedBlock != null) {
                list.add(cur.allocatedBlock);
            }
        }
        return list;
    }

    /**
     * 分配连续内存块（首次适应算法 + 链表节点拆分）
     * @param size 申请的内存大小（单位：字节）
     * @return 分配成功返回 MemoryBlock 对象（包含起始地址和大小）；失败返回 null
     */
    public synchronized MemoryBlock allocateMemory(int size)
    {
        if (size <= 0 || memory == null || size > memory.getSize()) {
            return null;
        }

        // 1. 从低地址链表头顺序查找第一个大小 >= size 的空闲分区
        PartitionNode target = null;
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            if (cur.free && cur.size >= size) {
                target = cur;
                break;
            }
        }

        // 2. 找到可分配分区：按需占用或拆分为“已分配 + 剩余空闲”两个节点
        if (target != null) {
            int allocAddr = target.startAddress;
            MemoryBlock newBlock = new MemoryBlock(allocAddr, size);

            if (target.size == size) {
                target.free = false;
                target.allocatedBlock = newBlock;
            } else {
                PartitionNode remainder = new PartitionNode(
                        allocAddr + size,
                        target.size - size,
                        true,
                        null
                );
                target.size = size;
                target.free = false;
                target.allocatedBlock = newBlock;
                insertAfter(target, remainder);
            }

            java.util.Map<String, Object> details = new java.util.HashMap<>();
            details.put("address", allocAddr);
            details.put("size", size);
            org.example.scau_os_simulation.kernel.Kernel.getInstance().getOperationLogger().info(
                    org.example.scau_os_simulation.logging.OperationLogger.OperationType.MEMORY_ALLOCATE,
                    "内存分配成功",
                    details
            );

            return newBlock;
        }

        // 3. 分配失败：记录失败日志（包含申请大小、当前最大连续空闲与总空闲）
        java.util.Map<String, Object> details = new java.util.HashMap<>();
        details.put("requestedSize", size);
        details.put("availableSize", memory.getSize() - getTotalUsedMemory());
        details.put("maxFreeBlockSize", getMaxFreeBlockSize());
        org.example.scau_os_simulation.kernel.Kernel.getInstance().getOperationLogger().info(
                org.example.scau_os_simulation.logging.OperationLogger.OperationType.MEMORY_ALLOCATE,
                "内存分配失败：连续空间不足",
                details
        );

        return null;
    }

    /**
     * 精准释放内存块并自动与前后相邻空闲分区合并
     * @param block 待释放的内存块对象（必须是 allocateMemory 返回的实例）
     */
    public synchronized void freeMemory(MemoryBlock block)
    {
        if (block == null) {
            return;
        }

        PartitionNode target = null;
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            if (!cur.free && cur.allocatedBlock == block) {
                target = cur;
                break;
            }
        }
        if (target == null) {
            return;
        }

        int freedAddr = target.startAddress;
        int freedSize = target.size;

        memory.clear(freedAddr, freedSize);
        target.free = true;
        target.allocatedBlock = null;

        // 向前合并相邻空闲分区
        if (target.prev != null && target.prev.free) {
            PartitionNode prevNode = target.prev;
            prevNode.size += target.size;
            unlink(target);
            target = prevNode;
        }

        // 向后合并相邻空闲分区
        if (target.next != null && target.next.free) {
            PartitionNode nextNode = target.next;
            target.size += nextNode.size;
            unlink(nextNode);
        }

        java.util.Map<String, Object> details = new java.util.HashMap<>();
        details.put("address", freedAddr);
        details.put("size", freedSize);
        org.example.scau_os_simulation.kernel.Kernel.getInstance().getOperationLogger().info(
                org.example.scau_os_simulation.logging.OperationLogger.OperationType.MEMORY_FREE,
                "内存释放成功",
                details
        );
    }

    /**
     * 内存碎片整理（紧凑算法）
     * 将所有已分配分区紧凑移至低地址 [0, currentAddress)，剩余空闲空间合并为尾部单个空闲节点
     */
    public synchronized void defragmentMemory()
    {
        if (memory == null || head == null) return;

        List<MemoryBlock> activeBlocks = getAllocatedBlocks();
        if (activeBlocks.isEmpty()) return;

        double beforeFragmentation = getFragmentationRate();

        int currentAddress = 0;
        PartitionNode newHead = null;
        PartitionNode newTail = null;

        for (MemoryBlock block : activeBlocks) {
            if (block.getStartAddress() != currentAddress) {
                memory.move(block.getStartAddress(), currentAddress, block.getSize());
                block.setStartAddress(currentAddress);
            }
            PartitionNode node = new PartitionNode(currentAddress, block.getSize(), false, block);
            if (newHead == null) {
                newHead = node;
            } else {
                newTail.next = node;
                node.prev = newTail;
            }
            newTail = node;
            currentAddress += block.getSize();
        }

        if (currentAddress < memory.getSize()) {
            PartitionNode freeTail = new PartitionNode(currentAddress, memory.getSize() - currentAddress, true, null);
            if (newHead == null) {
                newHead = freeTail;
            } else {
                newTail.next = freeTail;
                freeTail.prev = newTail;
            }
            newTail = freeTail;
        }

        this.head = newHead;
        this.tail = newTail;

        double afterFragmentation = getFragmentationRate();
        java.util.Map<String, Object> details = new java.util.HashMap<>();
        details.put("beforeFragmentation", String.format("%.1f%%", beforeFragmentation * 100));
        details.put("afterFragmentation", String.format("%.1f%%", afterFragmentation * 100));
        org.example.scau_os_simulation.kernel.Kernel.getInstance().getOperationLogger().info(
                org.example.scau_os_simulation.logging.OperationLogger.OperationType.MEMORY_DEFRAGMENT,
                "内存碎片整理完成",
                details
        );
    }

    /**
     * 内存碎片整理的便捷方法（简化接口）
     */
    public synchronized void defragment()
    {
        defragmentMemory();
    }

    private void insertAfter(PartitionNode node, PartitionNode newNode)
    {
        PartitionNode oldNext = node.next;
        newNode.prev = node;
        newNode.next = oldNext;
        node.next = newNode;
        if (oldNext != null) {
            oldNext.prev = newNode;
        } else {
            tail = newNode;
        }
    }

    private void unlink(PartitionNode node)
    {
        PartitionNode p = node.prev;
        PartitionNode n = node.next;
        if (p != null) {
            p.next = n;
        } else {
            head = n;
        }
        if (n != null) {
            n.prev = p;
        } else {
            tail = p;
        }
        node.prev = null;
        node.next = null;
    }

    /**
     * 计算内存碎片率：1 - (最大连续空闲块大小 / 总空闲内存大小)
     *
     * @return 碎片率（0.0 ~ 1.0，转换为百分比需×100）
     */
    public synchronized double getFragmentationRate()
    {
        if (memory == null) return 0.0;
        int totalMemory = memory.getSize();
        int usedMemory = getTotalUsedMemory();
        int freeMemory = totalMemory - usedMemory;

        if (freeMemory == 0 || usedMemory == 0) {
            return 0.0;
        }

        int maxFreeBlock = getMaxFreeBlockSize();
        return 1.0 - ((double) maxFreeBlock / freeMemory);
    }

    /**
     * 计算内存使用率
     * @return 使用率（0.0 ~ 1.0，转换为百分比需×100）
     */
    public synchronized double getMemoryUsageRate()
    {
        if (memory == null || memory.getSize() == 0) return 0.0;
        return (double) getTotalUsedMemory() / memory.getSize();
    }

    /**
     * 计算当前最大的连续空闲内存块大小（直接遍历分区链表中的空闲节点）
     * @return 最大连续空闲块大小（字节 B）
     */
    public synchronized int getMaxFreeBlockSize()
    {
        int maxFree = 0;
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            if (cur.free && cur.size > maxFree) {
                maxFree = cur.size;
            }
        }
        return maxFree;
    }

    /**
     * 计算已使用内存总量
     * @return 已使用内存大小（字节 B）
     */
    public synchronized int getTotalUsedMemory()
    {
        int total = 0;
        for (PartitionNode cur = head; cur != null; cur = cur.next) {
            if (!cur.free) {
                total += cur.size;
            }
        }
        return total;
    }
}