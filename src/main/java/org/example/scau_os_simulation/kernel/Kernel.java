package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.cli.CommandExecutor;
import org.example.scau_os_simulation.filesystem.FileSystem;
import org.example.scau_os_simulation.logging.OperationLogger;
import org.example.scau_os_simulation.memory.Memory;
import org.example.scau_os_simulation.performance.PerformanceMonitor;
import org.example.scau_os_simulation.process.Executable;
import org.example.scau_os_simulation.process.Process;
import org.example.scau_os_simulation.process.ProducerConsumerExecutable;
import org.example.scau_os_simulation.sync.SyncManager;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 操作系统内核核心类（Kernel）
 * 核心职责：
 * 1. 单例模式设计，作为整个模拟系统的全局入口和核心管控中心
 * 2. 初始化所有核心子系统（内存、文件系统、进程、设备、调度、同步等）
 * 3. 预置演示用的目录结构和可执行文件（支撑CPU/IO对比、文件搜索、进程同步演示）
 * 4. 提供系统级操作接口（启动/关闭内核、终端输出、系统状态查询）
 */
public class Kernel
{
    // 内核单例实例（全局唯一，通过getInstance获取）
    private static Kernel instance;

    // 进程管理器：负责进程的创建、销毁、状态管理、内存映射
    private ProcessManager processManager;
    // 内存管理器：负责内存块分配、释放、碎片整理
    private MemoryManager memoryManager;
    // 文件系统管理器：负责文件/目录的创建、删除、复制、查找
    private FileSystemManager fileSystemManager;
    // 设备管理器：负责IO设备管理、进程IO阻塞/唤醒、设备请求处理
    private DeviceManager deviceManager;
    // 调度器：实现进程调度算法，分配CPU执行权
    private Scheduler scheduler;
    // 同步管理器：负责信号量创建/操作，支撑进程同步（如生产者消费者模型）
    private SyncManager syncManager;
    // 操作日志器：记录系统关键操作（内存分配、进程调度、IO操作等）
    private OperationLogger operationLogger;
    // 性能监控器：实时监控CPU利用率、内存使用率、系统负载等指标（监控间隔100ms）
    private PerformanceMonitor performanceMonitor;
    // 命令执行器：解析并执行CLI终端输入的命令
    private CommandExecutor commandExecutor;

    // CPU模拟核心：执行进程指令，处理算术运算和IO请求
    private CPU cpu;

    // 终端输出监听器：内核输出内容到终端的回调函数（UI层实现）
    private Consumer<String> terminalListener;
    // 输出日志缓存：存储内核所有输出信息，用于回溯和展示
    private final List<String> outputLogs = new ArrayList<>();

    /**
     * 构造函数 - 初始化内核基础组件
     * 单例模式初始化，创建命令执行器实例
     */
    public Kernel()
    {
        instance = this;
        this.commandExecutor = new CommandExecutor(); // 初始化CLI命令执行器
    }

    /**
     * 获取内核单例实例
     * @return 全局唯一的Kernel实例
     */
    public static Kernel getInstance()
    {
        return instance;
    }

    /**
     * 内核初始化（核心方法）
     */
    public void initialize()
    {
        try
        {
            // 1. 初始化基础设施（512B 主存用户区数组、16KB FAT 文件系统）
            Memory memory = new Memory(Memory.USER_MEMORY_SIZE);
            memoryManager = new MemoryManager(memory); // 初始化内存管理器
            // 创建 256块 × 64B = 16KB 的 FAT 模拟磁盘（0~3 块存 FAT，第 4 块存根目录）
            FileSystem fileSystem = new FileSystem();
            fileSystemManager = new FileSystemManager(fileSystem); // 初始化文件系统管理器

            // 2. 初始化核心管理器
            processManager = new ProcessManager(memoryManager); // 进程管理器依赖内存管理器
            deviceManager = new DeviceManager(processManager); // 设备管理器依赖进程管理器

            // CPU初始化：关联进程管理器（获取待执行进程）和设备管理器（处理IO请求）
            cpu = new CPU(processManager, deviceManager);

            // 初始化同步、日志、性能监控组件
            syncManager = new SyncManager();
            operationLogger = new OperationLogger();
            performanceMonitor = new PerformanceMonitor(100); // 性能监控间隔100ms

            // =================================================================
            // 3. 创建符合题目要求的目录结构（>=5 目录，>=15 文件，名称遵循 8B FCB 3+1 规范）
            // =================================================================
            if (fileSystemManager.getDirectory("/usr/dat") == null) {
                fileSystemManager.createDirectory("/usr", "dat"); // 用户数据目录
            }
            if (fileSystemManager.getDirectory("/doc") == null) {
                fileSystemManager.createDirectory("/", "doc");          // 文档目录
                fileSystemManager.createDirectory("/doc", "wrk");       // 工作文档子目录
                fileSystemManager.createDirectory("/doc", "per");       // 个人文档子目录
            }

            // 创建 7 个普通文本/数据文件（连同 /sys/ker.s 共 8 个非可执行文件）
            String sampleText = "SCAU OS simulation test file.";
            fileSystemManager.createTextFile("/doc", "rdm.t", sampleText);
            fileSystemManager.createTextFile("/doc", "sec.l", "system audit log");
            fileSystemManager.createTextFile("/doc/wrk", "pln.t", sampleText);
            fileSystemManager.createTextFile("/doc/wrk", "bdg.d", "budget data");
            fileSystemManager.createTextFile("/doc/per", "pht.d", "image metadata");
            fileSystemManager.createTextFile("/doc/per", "dry.t", sampleText);
            fileSystemManager.createTextFile("/usr/dat", "cfg.t", "device=A,B,C;slice=6");

            // =================================================================
            // 4. 预置 10 个 .e 可执行文件（编译为 1 字节/条指令；!?? 均为 1 位整数 1..9）
            // =================================================================
            String[] execCpuNames = {"p1a.e", "p3b.e", "p5c.e"};
            String[] execIoNames = {"p2a.e", "p4b.e", "p6c.e"};
            char[] devCodes = {'A', 'B', 'C'};
            int[] cpuIoTimes = {2, 3, 4};
            int[] ioTimes = {5, 6, 7};

            for (int i = 0; i < 3; i++)
            {
                char dev = devCodes[i];

                // CPU 密集型：x=0 + 3*(12*x++ + !D?) + end = 41 条指令（41B）
                List<String> insCpu = new ArrayList<>();
                insCpu.add("x=" + i);
                for (int j = 0; j < 3; j++) {
                    for (int k = 0; k < 12; k++) insCpu.add("x++");
                    insCpu.add("!" + dev + cpuIoTimes[i]);
                }
                insCpu.add("end");
                fileSystemManager.createExecutable("/sys/exe", execCpuNames[i], insCpu);

                // IO 密集型：x=? + 4*(5*x++ + !D?) + end = 26 条指令（26B）
                List<String> insIo = new ArrayList<>();
                insIo.add("x=" + (i + 1));
                for (int j = 0; j < 4; j++) {
                    for (int k = 0; k < 5; k++) insIo.add("x++");
                    insIo.add("!" + dev + ioTimes[i]);
                }
                insIo.add("end");
                fileSystemManager.createExecutable("/sys/exe", execIoNames[i], insIo);
            }

            // 第 7 个可执行文件（>64 条指令，跨 2 个 FAT 盘块 = 72B）
            List<String> insMultiBlock = new ArrayList<>();
            insMultiBlock.add("x=10");
            for (int j = 0; j < 5; j++) {
                for (int k = 0; k < 12; k++) insMultiBlock.add("x++");
                insMultiBlock.add("x--");
                insMultiBlock.add("!A3");
            }
            insMultiBlock.add("end");
            fileSystemManager.createExecutable("/sys/exe", "p7m.e", insMultiBlock);

            // 第 8 个可执行文件（自减与双设备交替，29 条指令 = 29B）
            List<String> insDec = new ArrayList<>();
            insDec.add("x=50");
            insDec.add("!B2");
            for (int k = 0; k < 15; k++) insDec.add("x--");
            insDec.add("!C4");
            for (int k = 0; k < 10; k++) insDec.add("x--");
            insDec.add("end");
            fileSystemManager.createExecutable("/sys/exe", "p8d.e", insDec);

            // 5. 第 9、10 个可执行文件：生产者/消费者进程同步演示（prd.e 49B, cns.e 41B）
            syncManager.createSemaphore("mutex", 1);
            syncManager.createSemaphore("empty", 5);
            syncManager.createSemaphore("full", 0);
            fileSystemManager.createExecutable("/sys/exe", "prd.e", new ProducerConsumerExecutable("producer", 1, 8));
            fileSystemManager.createExecutable("/sys/exe", "cns.e", new ProducerConsumerExecutable("consumer", 1, 8));

            // 6. 按 PDF 要求：初始从预置可执行文件中随机选择 1 个创建进程，运行中再由调度器每隔随机时间产生新进程
            String[] startupExecPool = {"p1a.e", "p2a.e", "p3b.e", "p4b.e", "p5c.e", "p6c.e", "p7m.e", "p8d.e"};
            String firstExecName = startupExecPool[new java.util.Random().nextInt(startupExecPool.length)];
            Executable firstExec = fileSystemManager.loadExecutable("/sys/exe/" + firstExecName);
            String firstProcName = firstExecName.endsWith(".e")
                    ? firstExecName.substring(0, firstExecName.length() - 2)
                    : firstExecName;
            processManager.createProcess(firstProcName, 1, firstExec);

            // 7. 初始化调度器（关联进程管理器和设备管理器）
            scheduler = new Scheduler(processManager, deviceManager);

            // 记录内核初始化完成日志
            logOutput("内核初始化完成 (7 个目录 / 18 个文件 / 10 个 .e，初始随机加载: " + firstExecName + ")");

        } catch (Exception e)
        {
            e.printStackTrace(); // 打印异常堆栈，便于调试
            System.err.println("内核初始化失败: " + e.getMessage()); // 输出初始化失败原因
        }
    }

    /**
     * 启动内核（系统核心入口）
     * 启动调度器，开始进程调度和CPU指令执行
     */
    public void start()
    {
        if (scheduler != null) {
            scheduler.start(); // 启动调度器，开始进程调度循环
            // 记录调度器启动日志
            if (operationLogger != null) operationLogger.info(OperationLogger.OperationType.SYSTEM, "系统内核已启动调度", null);
        } else {
            System.err.println("严重错误: 调度器未初始化！"); // 调度器未初始化的错误提示
        }
    }

    /**
     * 关闭内核（系统退出入口）
     * 终止所有运行进程，停止调度器，释放系统资源
     */
    public void shutdown()
    {
        processManager.terminateAllProcesses(); // 终止所有进程
        if (scheduler != null) scheduler.stop(); // 停止调度器循环
    }

    // ==================== 核心组件Getter方法 ====================
    /**
     * 获取CPU模拟核心实例
     * @return CPU实例（负责指令执行）
     */
    public CPU getCPU() { return cpu; }

    /**
     * 获取进程管理器实例
     * @return 进程管理器（负责进程生命周期管理）
     */
    public ProcessManager getProcessManager() { return processManager; }

    /**
     * 获取内存管理器实例
     * @return 内存管理器（负责内存分配/释放）
     */
    public MemoryManager getMemoryManager() { return memoryManager; }

    /**
     * 获取文件系统管理器实例
     * @return 文件系统管理器（负责文件/目录操作）
     */
    public FileSystemManager getFileSystemManager() { return fileSystemManager; }

    /**
     * 获取设备管理器实例
     * @return 设备管理器（负责IO设备管理）
     */
    public DeviceManager getDeviceManager() { return deviceManager; }

    /**
     * 获取调度器实例
     * @return 调度器（负责进程调度）
     */
    public Scheduler getScheduler() { return scheduler; }

    /**
     * 获取同步管理器实例
     * @return 同步管理器（负责信号量操作）
     */
    public SyncManager getSyncManager() { return syncManager; }

    /**
     * 获取操作日志器实例
     * @return 操作日志器（记录系统关键操作）
     */
    public OperationLogger getOperationLogger() { return operationLogger; }

    /**
     * 获取性能监控器实例
     * @return 性能监控器（监控系统资源使用情况）
     */
    public PerformanceMonitor getPerformanceMonitor() { return performanceMonitor; }

    /**
     * 获取命令执行器实例
     * @return 命令执行器（解析CLI命令）
     */
    public CommandExecutor getCommandExecutor() { return commandExecutor; }

    // ==================== 终端输出相关方法 ====================
    /**
     * 设置终端输出监听器
     * @param listener 输出回调函数（接收内核输出字符串）
     */
    public void setTerminalListener(Consumer<String> listener) { this.terminalListener = listener; }

    /**
     * 记录内核输出日志（仅缓存，不输出到终端）
     * @param s 要记录的输出内容
     */
    public void logOutput(String s) { outputLogs.add(s); }

    /**
     * 输出内容到终端（线程安全）
     * 确保在JavaFX应用线程执行，避免UI线程异常
     * @param s 要输出到终端的内容
     */
    public void printToTerminal(String s) {
        outputLogs.add(s); // 先缓存到日志列表
        // 若终端监听器存在，在JavaFX应用线程执行回调
        if (terminalListener != null) javafx.application.Platform.runLater(() -> terminalListener.accept(s));
    }

    /**
     * 获取内核输出日志列表
     * @return 所有内核输出日志的列表
     */
    public List<String> getOutputLogs() { return outputLogs; }

    // ==================== 系统状态查询方法 ====================
    /**
     * 获取系统时钟（调度器时钟周期）
     * @return 系统时钟值（毫秒/时钟周期），调度器未初始化返回0
     */
    public long getSystemClock() {
        return scheduler == null ? 0 : scheduler.getSystemClock();
    }

    /**
     * 获取当前运行进程的时间片大小
     * @return 时间片大小，无运行进程返回0
     */
    public int getTimeSlice() {
        Process p = processManager == null ? null : processManager.getRunning();
        return p == null ? 0 : p.getPcb().getTimeSlice();
    }

    /**
     * 获取CPU利用率
     * @return CPU利用率（0.0~1.0），性能监控器未初始化返回0.0
     */
    public double getCpuUtilization() {
        return performanceMonitor == null ? 0.0 : performanceMonitor.getLatestSnapshot().getCpuUtilization();
    }

    /**
     * 获取内存利用率
     * @return 内存利用率（0.0~1.0），性能监控器未初始化返回0.0
     */
    public double getMemoryUtilization() {
        return performanceMonitor == null ? 0.0 : performanceMonitor.getLatestSnapshot().getMemoryUsage();
    }

    /**
     * 获取系统负载
     * @return 系统负载值（0.0~1.0），性能监控器未初始化返回0.0
     */
    public double getSystemLoad() {
        return performanceMonitor == null ? 0.0 : performanceMonitor.getLatestSnapshot().getSystemLoad();
    }
}