package org.example.scau_os_simulation.memory;

import java.util.Arrays;

/**
 * 物理内存用户区模型 - 使用 512 字节数组模拟主存用户区并提供受越界保护的字节级读写
 */
public class Memory
{
    public static final int USER_MEMORY_SIZE = 512;

    private final int size;
    private final byte[] data;

    public Memory()
    {
        this(USER_MEMORY_SIZE);
    }

    /**
     * 构造函数
     * @param size 用户区总容量（字节）
     */
    public Memory(int size)
    {
        this.size = Math.max(0, size);
        this.data = new byte[this.size];
    }

    /**
     * 获取总容量（字节）
     */
    public int getSize()
    {
        return size;
    }

    /**
     * 向指定起始地址写入字节数据（带存储保护越界检查）
     */
    public synchronized boolean write(int startAddress, byte[] bytes)
    {
        if (bytes == null || startAddress < 0 || startAddress + bytes.length > size) {
            return false;
        }
        System.arraycopy(bytes, 0, data, startAddress, bytes.length);
        return true;
    }

    /**
     * 从指定起始地址读取指定长度字节（带存储保护越界检查）
     */
    public synchronized byte[] read(int startAddress, int length)
    {
        if (length <= 0 || startAddress < 0 || startAddress + length > size) {
            return new byte[0];
        }
        return Arrays.copyOfRange(data, startAddress, startAddress + length);
    }

    /**
     * 从指定地址读取单个字节（带存储保护越界检查）
     */
    public synchronized byte read(int address)
    {
        if (address < 0 || address >= size) {
            return 0;
        }
        return data[address];
    }

    /**
     * 清理释放区间的数据
     */
    public synchronized void clear(int startAddress, int length)
    {
        if (length <= 0 || startAddress < 0) return;
        int end = Math.min(size, startAddress + length);
        if (startAddress < end) {
            Arrays.fill(data, startAddress, end, (byte) 0);
        }
    }

    /**
     * 内存碎片整理时搬移块内字节数据
     */
    public synchronized void move(int fromAddr, int toAddr, int length)
    {
        if (length <= 0 || fromAddr == toAddr) return;
        if (fromAddr < 0 || toAddr < 0 || fromAddr + length > size || toAddr + length > size) return;
        System.arraycopy(data, fromAddr, data, toAddr, length);
        if (toAddr < fromAddr) {
            int clearStart = Math.max(toAddr + length, fromAddr);
            Arrays.fill(data, clearStart, fromAddr + length, (byte) 0);
        } else {
            int clearEnd = Math.min(toAddr, fromAddr + length);
            Arrays.fill(data, fromAddr, clearEnd, (byte) 0);
        }
    }
}
