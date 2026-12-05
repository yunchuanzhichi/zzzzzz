package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.memory.MemoryBlock;
import org.example.scau_os_simulation.process.Executable;
import org.example.scau_os_simulation.process.PCB;
import org.example.scau_os_simulation.process.Process;
import org.example.scau_os_simulation.process.ProcessState;

import java.util.*;

/**
 * 进程管理器（ProcessManager）
 * 核心职责：作为操作系统内核的核心模块之一，全权负责进程的全生命周期管理，包括：
 * 1. 进程创建（分配PID、内存、初始化PCB）
 * 2. 进程终止（释放内存、清理队列、更新运行状态）
 * 3. 进程调度（实现就绪队列/阻塞队列管理、CPU上下文切换、闲逛进程兜底）
 * 4. 进程状态切换（就绪→运行、运行→阻塞、阻塞→就绪等）
 * 5. 调度辅助逻辑（时间片耗尽处理、设备完成后的进程唤醒、优先级老化机制）
 */
public class ProcessManager
{
    public static final int MAX_PCB_COUNT = 10;

    /** 调度策略：默认按 PDF 要求采用时间片轮转（RR），可选保留优先级老化 */
    public enum SchedulingPolicy {
        ROUND_ROBIN,
        PRIORITY_AGING
    }

    private SchedulingPolicy schedulingPolicy = SchedulingPolicy.ROUND_ROBIN;

    /** 系统区固定大小 PCB 数组（最多 10 个 PCB） */
    private final PCB[] pcbTable = new PCB[MAX_PCB_COUNT];

    /**
     * 系统中所有活动进程的列表（与 pcbTable 槽位保持同步，供 UI 展示）
     */
    private final List<Process> processes;

    /**
     * 空白 PCB 槽位队列（系统区最多容纳 10 个 PCB）
     */
    private final Deque<Integer> freePcbSlots = new ArrayDeque<>();

    /**
     * 内存管理器引用
     * 作用：进程创建时分配内存块，进程终止时释放内存块，依赖内存管理器完成物理内存的管理
     */
    private final MemoryManager memoryManager;

    /**
     * 下一个要分配的进程ID（PID）
     * 作用：保证每个进程的PID唯一，创建进程时自增
     */
    private int nextPid = 0;


    /**
     * 等待装入 512B 用户区内存的挂起进程请求
     */
    public static class PendingProcess
    {
        private final String name;
        private final int priority;
        private final Executable executable;
        private final int memorySize;

        public PendingProcess(String name, int priority, Executable executable, int memorySize)
        {
            this.name = name;
            this.priority = priority;
            this.executable = executable;
            this.memorySize = memorySize;
        }

        public String getName() { return name; }
        public int getPriority() { return priority; }
        public Executable getExecutable() { return executable; }
        public int getMemorySize() { return memorySize; }
    }

    private final List<Process> readyQueue = new ArrayList<>();
    private final Deque<Process> blockedQueue = new ArrayDeque<>();
    private final Deque<PendingProcess> waitingMemoryQueue = new ArrayDeque<>();
    private boolean lastCreateQueued = false;
    private String lastCreateMessage = "";

    private Process running;
    private final Process idleProcess;


    /**
     * 构造函数：初始化进程管理器核心资源
     * @param memoryManager 内存管理器实例（依赖注入，用于进程内存分配/释放）
     */
    public ProcessManager(MemoryManager memoryManager)
    {
        // 初始化内存管理器引用
        this.memoryManager = memoryManager;
        // 初始化系统进程总列表与 10 个空白 PCB 槽位
        this.processes = new ArrayList<>();
        for (int i = 0; i < MAX_PCB_COUNT; i++) {
            this.freePcbSlots.addLast(i);
        }

        // 初始化闲逛进程：操作系统必备的兜底进程
        // 1. 构造闲逛进程的PCB：PID=-1（特殊标识，区别于用户进程）、名称"IDLE (闲逛)"、优先级0（最低）、内存块null（无需内存）
        PCB idlePcb = new PCB(-1, "IDLE (闲逛)", 0, null);
        // 2. 创建闲逛进程对象
        this.idleProcess = new Process(idlePcb);
        // 3. 为闲逛进程设置空指令序列：模拟CPU空转（死循环执行x=0、x++、x--）
        Executable idleExec = new Executable(Arrays.asList("x=0", "x++", "x--"));
        this.idleProcess.setExecutable(idleExec);
    }


    // --- 线程安全的Getter方法 ---
    /**
     * 获取系统中所有进程的副本（线程安全）
     * 设计原因：返回新ArrayList副本，避免外部修改原列表导致数据混乱
     * @return 所有进程的只读副本列表
     */
    public synchronized List<Process> getProcesses() { return new ArrayList<>(processes); }

    /**
     * 获取就绪队列的副本（线程安全）
     * @return 就绪队列的只读副本列表
     */
    public synchronized List<Process> getReadyQueue() { return new ArrayList<>(readyQueue); }

    /**
     * 获取阻塞队列的副本（线程安全）
     * @return 阻塞队列的只读副本双端队列
     */
    public synchronized Deque<Process> getBlockedQueue() { return new ArrayDeque<>(blockedQueue); }

    /**
     * 获取当前运行的进程（线程安全）
     * @return 当前运行的进程（可能为闲逛进程或null）
     */
    public synchronized Process getRunning() { return running; }

    public synchronized int getFreePcbCount() { return freePcbSlots.size(); }

    public synchronized Deque<Integer> getFreePcbSlots() { return new ArrayDeque<>(freePcbSlots); }

    public synchronized List<PendingProcess> getWaitingMemoryQueue() { return new ArrayList<>(waitingMemoryQueue); }

    public synchronized PCB[] getPcbTable() { return Arrays.copyOf(pcbTable, pcbTable.length); }

    public synchronized SchedulingPolicy getSchedulingPolicy() { return schedulingPolicy; }

    public synchronized void setSchedulingPolicy(SchedulingPolicy schedulingPolicy) {
        if (schedulingPolicy != null) this.schedulingPolicy = schedulingPolicy;
    }

    public synchronized boolean isLastCreateQueued() { return lastCreateQueued; }

    public synchronized String getLastCreateMessage() { return lastCreateMessage; }

    /**
     * 检查是否存在闲逛进程
     * @return 存在返回true，否则返回false
     */
    public boolean hasIdleProcess() { return idleProcess != null; }


    /**
     * 获取闲逛进程实例
     * @return 闲逛进程对象
     */
    public Process getIdleProcess() { return idleProcess; }


    /**
     * 创建新用户进程（严格遵循进程创建原语 create() 逻辑，并修正 PDF 第四步错印）
     * 1. 校验程序大小是否超过 512B 用户区总容量
     * 2. 向系统区申请空白 PCB（最多 10 个）
     * 3. 按可执行文件实际大小（每条指令占 1 字节）向 512B 用户区申请动态分区；若当前连续空间不足则进入内存等待队列
     * 4. 装入用户区字节数组并初始化 PCB，置为就绪态链入就绪队列
     */
    public synchronized Process createProcess(String name, int priority, Executable executable)
    {
        lastCreateQueued = false;
        lastCreateMessage = "";

        int memorySize = calculateRequiredMemory(executable);
        int totalUserMem = memoryManager.getMemory() == null ? 0 : memoryManager.getMemory().getSize();
        if (memorySize > totalUserMem)
        {
            lastCreateMessage = "创建失败: 程序大小 (" + memorySize + " B) 超过 " + totalUserMem + " B 用户区总容量";
            Kernel.getInstance().printToTerminal(lastCreateMessage);
            return null;
        }

        // 若当前没有空闲 PCB 槽位，拒绝创建
        if (freePcbSlots.isEmpty())
        {
            lastCreateMessage = "创建失败: 已达最大 PCB 数量上限 (" + MAX_PCB_COUNT + ")";
            Kernel.getInstance().printToTerminal(lastCreateMessage);
            return null;
        }

        // 按可执行文件实际字节数动态申请 512B 用户区；若当前无法满足则等待
        MemoryBlock block = memoryManager.allocateMemory(memorySize);
        if (block == null)
        {
            waitingMemoryQueue.addLast(new PendingProcess(name, priority, executable, memorySize));
            lastCreateQueued = true;
            lastCreateMessage = "内存不足 (需要 " + memorySize + " B，最大连续空闲 "
                    + memoryManager.getMaxFreeBlockSize() + " B)，'" + name + "' 已进入内存等待队列";
            Kernel.getInstance().printToTerminal(lastCreateMessage);
            return null;
        }

        int slot = freePcbSlots.pollFirst();
        return instantiateReadyProcess(name, priority, executable, memorySize, block, slot);
    }

    private Process instantiateReadyProcess(String name, int priority, Executable executable,
                                            int memorySize, MemoryBlock block, int slot)
    {
        if (executable != null) {
            byte[] codeBytes = encodeExecutableForMemory(executable, memorySize);
            memoryManager.getMemory().write(block.getStartAddress(), codeBytes);
        }

        PCB pcb = new PCB(nextPid++, name, priority, block);
        pcb.setPcbSlot(slot);
        pcbTable[slot] = pcb;
        Process process = new Process(pcb);
        if (executable != null) {
            process.setExecutable(executable);
        }

        processes.add(process);
        process.ready();
        readyQueue.add(process);

        Map<String, Object> details = new HashMap<>();
        details.put("pid", pcb.getPid());
        details.put("name", name);
        details.put("memorySize", memorySize);
        details.put("pcbSlot", slot);
        Kernel.getInstance().getOperationLogger().info(
                org.example.scau_os_simulation.logging.OperationLogger.OperationType.PROCESS_CREATE,
                "创建进程成功", details
        );

        if (Kernel.getInstance().getScheduler() != null) {
            Kernel.getInstance().getScheduler().wakeUp();
        }

        lastCreateMessage = "进程创建成功 (PID: " + pcb.getPid() + ", 占用 " + memorySize + " B)";
        return process;
    }

    /**
     * 兼容无参可执行文件的进程创建重载
     */
    public synchronized Process createProcess(String name, int priority)
    {
        return createProcess(name, priority, null);
    }

    private int calculateRequiredMemory(Executable executable)
    {
        if (executable == null) {
            return 1;
        }
        return Math.max(1, executable.length());
    }

    private byte[] encodeExecutableForMemory(Executable executable, int size)
    {
        byte[] bytes = new byte[size];
        byte[] bytecode = executable.getBytecode();
        if (bytecode.length > 0) {
            System.arraycopy(bytecode, 0, bytes, 0, Math.min(size, bytecode.length));
        }
        return bytes;
    }

    /**
     * 终止指定PID的进程（核心方法）
     * 执行流程：1. 查找进程 → 2. 释放内存 → 3. 清理队列 → 4. 重新调度
     * @param pid 要终止的进程ID
     */
    public synchronized void terminateProcess(int pid)
    {
        // 步骤1：查找要终止的进程（内部私有方法，避免重复逻辑）
        Process process = findProcessInternal(pid);
        if (process != null)
        {
            // 步骤2：释放进程占用的内存块并回收系统区 PCB 数组槽位
            memoryManager.freeMemory(process.getPcb().getMemoryBlock());
            int slot = process.getPcb().getPcbSlot();
            if (slot >= 0 && slot < MAX_PCB_COUNT) {
                pcbTable[slot] = null;
                freePcbSlots.addLast(slot);
                process.getPcb().setPcbSlot(-1);
            }
            // 步骤3：从系统总列表移除进程
            processes.remove(process);

            // 步骤4：记录进程终止日志
            Kernel.getInstance().getOperationLogger().info(
                    org.example.scau_os_simulation.logging.OperationLogger.OperationType.PROCESS_TERMINATE,
                    "进程终止: " + process.getPcb().getName(), null
            );

            // 步骤5：判断被终止的是否是当前运行的进程
            boolean wasRunning = (running == process);
            if (wasRunning) running = null;

            // 步骤6：从就绪队列/阻塞队列中移除进程（无论进程处于哪个队列）
            readyQueue.remove(process);
            blockedQueue.remove(process);

            // 步骤7：释放内存与 PCB 槽位后，尝试装入因内存不足而等待的进程
            tryAdmitWaitingProcesses();

            // 步骤8：若终止的是运行中的进程，立即调度下一个进程
            if (wasRunning) scheduleNext();
        }
    }

    /**
     * 尝试按 FIFO 顺序将内存等待队列中的挂起进程装入 512B 用户区
     */
    public synchronized int tryAdmitWaitingProcesses()
    {
        int admitted = 0;
        while (!waitingMemoryQueue.isEmpty() && !freePcbSlots.isEmpty())
        {
            PendingProcess req = waitingMemoryQueue.peekFirst();
            MemoryBlock block = memoryManager.allocateMemory(req.getMemorySize());
            if (block == null) {
                break;
            }
            waitingMemoryQueue.pollFirst();
            int slot = freePcbSlots.pollFirst();
            Process loaded = instantiateReadyProcess(
                    req.getName(), req.getPriority(), req.getExecutable(),
                    req.getMemorySize(), block, slot
            );
            Kernel.getInstance().printToTerminal(
                    "内存空闲，等待进程已装入: " + req.getName()
                            + " (PID: " + loaded.getPcb().getPid() + ", 占用 " + req.getMemorySize() + " B)"
            );
            admitted++;
        }
        return admitted;
    }

    /**
     * 整理内存碎片并尝试装入等待中的进程
     */
    public synchronized int defragmentMemoryAndAdmit()
    {
        memoryManager.defragment();
        return tryAdmitWaitingProcesses();
    }

    /**
     * 终止系统中所有用户进程（保留闲逛进程）
     * 执行逻辑：先清空等待队列，再遍历进程副本列表逐个终止
     */
    public synchronized void terminateAllProcesses()
    {
        waitingMemoryQueue.clear();
        // 创建进程列表副本，避免遍历过程中修改原列表引发ConcurrentModificationException
        List<Process> copy = new ArrayList<>(processes);
        for (Process p : copy) terminateProcess(p.getPcb().getPid());
    }

    /**
     * 对外提供的进程查找方法（线程安全）
     * @param pid 要查找的进程ID
     * @return 找到返回进程对象，否则返回null
     */
    public synchronized Process findProcess(int pid)
    {
        return findProcessInternal(pid);
    }

    /**
     * 内部私有进程查找方法（避免重复逻辑）
     * @param pid 要查找的进程ID
     * @return 找到返回进程对象，否则返回null
     */
    private Process findProcessInternal(int pid) {
        // 遍历系统总进程列表，匹配PID
        for (Process p : processes) if (p.getPcb().getPid() == pid) return p;
        return null;
    }

    /**
     * 执行CPU上下文切换（保存旧进程现场 → 切换新进程 → 恢复新进程现场）
     * @param nextProcess 要切换到的目标进程
     */
    public synchronized void contextSwitch(Process nextProcess) {
        CPU cpu = Kernel.getInstance() != null ? Kernel.getInstance().getCPU() : null;

        // 步骤1：保存当前进程现场并处理队列去向
        if (running != null && running != idleProcess && running.getPcb().getState() != ProcessState.TERMINATED) {
            if (cpu != null) cpu.saveContext(running.getPcb());
            running.ready();
            readyQueue.add(running);
        } else if (running == idleProcess && cpu != null) {
            cpu.saveContext(idleProcess.getPcb());
        }

        // 步骤2：切换到新进程并恢复现场
        running = nextProcess;
        if (running != null) {
            running.run();
            running.getPcb().resetTimeSlice();
            if (cpu != null) cpu.restoreContext(running.getPcb());
        }
    }

    /**
     * 调度核心逻辑（默认按 PDF 要求执行 FIFO 时间片轮转 RR，支持切换优先级老化）
     */
    public synchronized void scheduleNext()
    {
        CPU cpu = Kernel.getInstance() != null ? Kernel.getInstance().getCPU() : null;

        // 步骤1：如采用优先级老化策略，提升就绪队列等待进程的动态优先级
        if (schedulingPolicy == SchedulingPolicy.PRIORITY_AGING) {
            for (Process p : readyQueue) p.getPcb().incrementWaitingTime();
        }

        // 步骤2：保存当前运行进程现场（非闲逛进程且仍为运行态时放回就绪队列尾部）
        if (running != null && running != idleProcess && running.getPcb().getState() == ProcessState.RUNNING) {
            if (cpu != null) cpu.saveContext(running.getPcb());
            running.ready();
            readyQueue.add(running);
        } else if (running == idleProcess && cpu != null) {
            cpu.saveContext(idleProcess.getPcb());
        }

        // 步骤3：就绪队列为空时，切换至闲逛进程并恢复其现场
        if (readyQueue.isEmpty()) {
            running = idleProcess;
            if (running != null) {
                running.getPcb().setState(ProcessState.RUNNING);
                if (cpu != null) cpu.restoreContext(running.getPcb());
            }
            return;
        }

        // 步骤4：选择下一个进程（默认 RR 取队首；可选优先级老化取最高优先级）
        Process next;
        if (schedulingPolicy == SchedulingPolicy.ROUND_ROBIN) {
            next = readyQueue.remove(0);
        } else {
            next = readyQueue.stream()
                    .max(Comparator.comparingInt(p -> p.getPcb().getPriority()))
                    .orElse(null);
            if (next != null) {
                readyQueue.remove(next);
            }
        }

        // 步骤5：切换为运行态、重置时间片=6，并恢复现场到 CPU 寄存器
        if (next != null) {
            running = next;
            running.run();
            running.getPcb().resetTimeSlice();
            running.getPcb().resetWaitingTime();
            if (cpu != null) cpu.restoreContext(running.getPcb());
        }
    }

    /**
     * 时间片耗尽处理方法
     * 触发时机：当前运行进程的时间片用完时，由调度器调用
     * 执行逻辑：直接触发调度，选择下一个进程执行
     */
    public synchronized void onTimeSliceEnd()
    {
        scheduleNext();
    }

    /**
     * 进程阻塞处理方法
     * 触发时机：进程请求资源（如设备IO）未满足时调用
     * @param pid 要阻塞的进程ID
     */
    public synchronized void onProcessBlocked(int pid)
    {
        // 查找要阻塞的进程
        Process p = findProcessInternal(pid);
        if (p == null) return;

        // 从就绪队列移除（若存在）
        readyQueue.remove(p);
        // 加入阻塞队列尾部
        blockedQueue.addLast(p);
        // 设置进程状态为阻塞
        p.block();

        // 若被阻塞的是当前运行进程，立即调度下一个进程
        if (running == p) {
            running = null;
            scheduleNext();
        }
    }

    /**
     * 设备完成后的进程唤醒方法
     * 触发时机：进程等待的设备资源完成（如IO完成）时调用
     * @param pid 要唤醒的进程ID
     */
    public synchronized void onDeviceComplete(int pid)
    {
        // 查找要唤醒的进程
        Process p = findProcessInternal(pid);
        if (p == null) return;

        // 从阻塞队列移除
        blockedQueue.remove(p);
        // 设置进程状态为就绪
        p.ready();
        // 加入就绪队列，等待调度
        readyQueue.add(p);

        // 唤醒调度器，立即处理新就绪的进程
        if (Kernel.getInstance().getScheduler() != null) {
            Kernel.getInstance().getScheduler().wakeUp();
        }
    }
}