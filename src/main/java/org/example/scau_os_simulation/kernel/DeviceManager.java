package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.device.Device;
import org.example.scau_os_simulation.device.DeviceRequest;
import org.example.scau_os_simulation.device.DeviceType;
import org.example.scau_os_simulation.process.PCB;
import org.example.scau_os_simulation.process.ProcessState;

import java.util.*;

/**
 * 设备管理器 - 管理设备与请求队列
 * <p>
 * 职责总览：
 * - 管理不同类型（A/B/C）的设备集合与其等待队列；同类设备可能有多个。
 * - 提供统一的 `requestDevice/tick` 入口以支撑调度循环。
 * - 与 `ProcessManager` 协作，负责在设备占用/完成时更新进程状态与队列。
 *
 * 【线程安全修复】增加 synchronized 和防御性复制
 */
public class DeviceManager
{
    /**
     * 每类设备的实体列表（同类可能有多个实例）
     */
    private final Map<DeviceType, List<Device>> devices = new EnumMap<>(DeviceType.class);
    /**
     * 每类设备的等待队列（FIFO），存放未能立即分配的请求
     */
    private final Map<DeviceType, Deque<DeviceRequest>> waitQueues = new EnumMap<>(DeviceType.class);
    /**
     * 设备完成待 CPU 响应的进程 PID 队列（由设备倒计时归零入队，CPU 响应 PSW I/O 中断时取走唤醒）
     */
    private final Deque<Integer> completedPids = new ArrayDeque<>();
    /**
     * 进程管理器：用于更新进程的阻塞/就绪状态与队列
     */
    private final ProcessManager processManager;


    /**
     * 构造函数：初始化设备与等待队列（PDF 要求：A 2台、B 3台、C 3台，共 8 台）
     */
    public DeviceManager(ProcessManager processManager)
    {
        this.processManager = processManager;
        // 初始化三类设备的存储容器
        devices.put(DeviceType.A, new ArrayList<>());
        devices.put(DeviceType.B, new ArrayList<>());
        devices.put(DeviceType.C, new ArrayList<>());
        // 初始化对应的等待队列
        waitQueues.put(DeviceType.A, new ArrayDeque<>());
        waitQueues.put(DeviceType.B, new ArrayDeque<>());
        waitQueues.put(DeviceType.C, new ArrayDeque<>());

        // 按题目规格初始化：A×2、B×3、C×3（共 8 台独占设备）
        devices.get(DeviceType.A).add(new Device(DeviceType.A, "A1"));
        devices.get(DeviceType.A).add(new Device(DeviceType.A, "A2"));
        devices.get(DeviceType.B).add(new Device(DeviceType.B, "B1"));
        devices.get(DeviceType.B).add(new Device(DeviceType.B, "B2"));
        devices.get(DeviceType.B).add(new Device(DeviceType.B, "B3"));
        devices.get(DeviceType.C).add(new Device(DeviceType.C, "C1"));
        devices.get(DeviceType.C).add(new Device(DeviceType.C, "C2"));
        devices.get(DeviceType.C).add(new Device(DeviceType.C, "C3"));
    }




    /**
     * 申请设备
     * 若存在空闲设备则立即分配并将进程置为阻塞；否则加入等待队列。
     *
     * @param pid       申请进程PID
     * @param type      设备类型
     * @param timeUnits 预计使用时间片数量
     * @return 是否成功立即分配
     */
    public synchronized boolean requestDevice(int pid, DeviceType type, int timeUnits)
    {
        // 尝试立即分配同类中的空闲设备
        for (Device d : devices.get(type))
        {
            if (!d.isInUse())
            {
                d.allocate(pid, timeUnits);                       // 标记设备被该进程占用
                // processManager.findProcess 现在是线程安全的
                PCB pcb = processManager.findProcess(pid).getPcb();
                pcb.setState(ProcessState.BLOCKED); // 进程阻塞，等待设备完成
                pcb.setBlockReason(type.name());
                processManager.onProcessBlocked(pid);             // 从就绪队列移至阻塞队列
                return true;                                      // 立即分配成功
            }
        }

        // 无空闲设备：入队等待
        waitQueues.get(type).addLast(new DeviceRequest(pid, type, timeUnits));
        PCB pcb = processManager.findProcess(pid).getPcb();
        pcb.setState(ProcessState.BLOCKED);
        pcb.setBlockReason(type.name());
        processManager.onProcessBlocked(pid);
        return false;                                             // 暂未分配（进入等待队列）
    }

    /**
     * 时间推进
     * 所有设备 remainingTime 递减；完成时立即释放设备、尝试分配给等待队列，
     * 并置 CPU PSW 的 I/O 中断位，等待 CPU() 响应唤醒进程。
     */
    public synchronized void tick()
    {
        boolean hasIoCompletion = false;
        for (DeviceType t : devices.keySet())
        {
            for (Device d : devices.get(t))
            {
                d.tick();
                if (d.isComplete())
                {
                    int pid = d.getUsedByPid();   // 记录完成的进程 PID
                    d.release();                  // 归零时立即释放设备占用
                    completedPids.addLast(pid);   // 记录待 I/O 中断唤醒的进程 PID
                    hasIoCompletion = true;
                }
            }
            // 同类设备全部 tick 后再从等待队列分配，避免新分配设备在同一周期被重复 tick
            allocateFromQueue(t);
        }

        if (hasIoCompletion) {
            CPU cpu = Kernel.getInstance() != null ? Kernel.getInstance().getCPU() : null;
            if (cpu != null) {
                cpu.raiseInterrupt(CPU.PSW_IO_INTERRUPT);
            } else {
                // 兼容独立测试场景（无 CPU 实例时直接完成唤醒）
                for (Integer pid : pollCompletedPids()) {
                    processManager.onDeviceComplete(pid);
                }
            }
        }
    }

    /**
     * 取出所有已完成 I/O 等待、待 CPU 中断唤醒的进程 PID
     */
    public synchronized List<Integer> pollCompletedPids()
    {
        List<Integer> list = new ArrayList<>(completedPids.size());
        while (!completedPids.isEmpty()) {
            list.add(completedPids.pollFirst());
        }
        return list;
    }

    /**
     * 从等待队列尝试分配空闲设备 (内部调用，此时已在 tick 的同步块中)
     */
    private void allocateFromQueue(DeviceType type)
    {
        // 尝试为指定类型的空闲设备分配队头请求（若存在）
        Deque<DeviceRequest> q = waitQueues.get(type);
        for (Device d : devices.get(type))
        {
            if (!d.isInUse())
            {
                DeviceRequest req = q.pollFirst(); // 取队头请求（FIFO）
                if (req != null)
                {
                    d.allocate(req.pid(), req.timeUnits()); // 分配设备给该请求
                }
            }
        }
    }

    /**
     * 获取设备清单 (原始Map，建议仅内部使用或只读)
     */
    public Map<DeviceType, List<Device>> getDevices()
    {
        return devices;
    }

    /**
     * 获取设备等待队列 (原始Map，建议仅内部使用或只读)
     */
    public Map<DeviceType, Deque<DeviceRequest>> getWaitQueues()
    {
        return waitQueues;
    }

    /**
     * 获取所有设备的扁平化列表（副本）
     * 返回新列表，确保 UI 遍历安全
     */
    public synchronized java.util.List<Device> getAllDevices()
    {
        java.util.List<Device> list = new java.util.ArrayList<>();
        for (java.util.List<Device> ds : devices.values()) list.addAll(ds);
        return list;
    }

    /**
     * 获取指定类型的等待队列（副本）
     * 返回新队列，确保 UI 遍历安全
     */
    public synchronized java.util.Deque<DeviceRequest> getWaitingQueue(DeviceType type)
    {
        Deque<DeviceRequest> original = waitQueues.get(type);
        return original != null ? new ArrayDeque<>(original) : new ArrayDeque<>();
    }
}