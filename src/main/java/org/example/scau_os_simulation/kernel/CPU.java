package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.device.DeviceType;
import org.example.scau_os_simulation.process.PCB;
import org.example.scau_os_simulation.process.Process;

/**
 * CPU模拟器类
 * 功能：模拟全局 CPU 寄存器（AX、PC、IR、PSW）、3 位中断检测与现场保存/恢复，
 * 从 512B 用户区字节数组读取 1 字节指令并解释执行。
 */
public class CPU
{
    /** PSW 中断位定义：bit0=end 软中断，bit1=时间片到时钟中断，bit2=设备 I/O 中断 */
    public static final int PSW_END_INTERRUPT = 1;
    public static final int PSW_TIME_INTERRUPT = 1 << 1;
    public static final int PSW_IO_INTERRUPT = 1 << 2;

    /** 全局模拟 CPU 寄存器：AX(累加器)、PC(程序计数器)、IR(指令寄存器)、PSW(程序状态字) */
    private int ax = 0;
    private int pc = 0;
    private String ir = "";
    private volatile int psw = 0;
    private volatile int lastInterruptSnapshot = 0;
    private int pendingEndPid = -1;

    private final ProcessManager processManager;
    private final DeviceManager deviceManager;

    public CPU(ProcessManager pm, DeviceManager dm)
    {
        this.processManager = pm;
        this.deviceManager = dm;
    }

    public synchronized int getAx() { return ax; }
    public synchronized int getPc() { return pc; }
    public synchronized String getIr() { return ir; }
    public synchronized int getPsw() { return psw; }

    /**
     * 获取用于界面展示的 PSW 3 位状态说明（当前位 + 最近触发的中断位）
     */
    public synchronized String getPswDisplay()
    {
        int active = this.psw;
        String bits = String.format("%d%d%d",
                (active & PSW_IO_INTERRUPT) != 0 ? 1 : 0,
                (active & PSW_TIME_INTERRUPT) != 0 ? 1 : 0,
                (active & PSW_END_INTERRUPT) != 0 ? 1 : 0);
        int shown = active != 0 ? active : lastInterruptSnapshot;
        if (shown == 0) {
            return bits + " (无中断)";
        }
        StringBuilder sb = new StringBuilder(bits).append(" (");
        if ((shown & PSW_IO_INTERRUPT) != 0) sb.append("IO ");
        if ((shown & PSW_TIME_INTERRUPT) != 0) sb.append("TIME ");
        if ((shown & PSW_END_INTERRUPT) != 0) sb.append("END ");
        return sb.toString().trim() + ")";
    }

    /**
     * 保存 CPU 现场到目标 PCB（不含栈）
     */
    public synchronized void saveContext(PCB pcb)
    {
        if (pcb == null) return;
        pcb.setAx(this.ax);
        pcb.setPc(this.pc);
        pcb.setIr(this.ir);
    }

    /**
     * 从目标 PCB 恢复现场到 CPU 全局寄存器
     */
    public synchronized void restoreContext(PCB pcb)
    {
        if (pcb == null) {
            this.ax = 0;
            this.pc = 0;
            this.ir = "";
            return;
        }
        this.ax = pcb.getAx();
        this.pc = pcb.getPc();
        this.ir = pcb.getIr();
    }

    /**
     * 置位 PSW 中断标志位
     */
    public synchronized void raiseInterrupt(int interruptMask)
    {
        this.psw |= interruptMask;
    }

    /**
     * 执行指令前响应并清零 PSW 3 个中断 bit（I/O 完成中断、end 软中断、时间片时钟中断）
     */
    public void handleInterrupts()
    {
        int pending;
        int endPid;
        synchronized (this) {
            pending = this.psw;
            endPid = this.pendingEndPid;
            if (pending != 0) {
                this.lastInterruptSnapshot = pending;
            }
            if ((pending & PSW_IO_INTERRUPT) != 0) {
                this.psw &= ~PSW_IO_INTERRUPT;
            }
            if ((pending & PSW_END_INTERRUPT) != 0) {
                this.psw &= ~PSW_END_INTERRUPT;
                this.pendingEndPid = -1;
            }
            if ((pending & PSW_TIME_INTERRUPT) != 0) {
                this.psw &= ~PSW_TIME_INTERRUPT;
            }
        }

        // 1. 响应设备 I/O 完成中断：唤醒完成 I/O 的进程进入就绪队列
        if ((pending & PSW_IO_INTERRUPT) != 0) {
            for (Integer pid : deviceManager.pollCompletedPids()) {
                processManager.onDeviceComplete(pid);
            }
        }

        // 2. 响应 end 软中断：显示结果并调用 destroy() 撤销进程及调度
        if ((pending & PSW_END_INTERRUPT) != 0 && endPid >= 0) {
            Process p = processManager.findProcess(endPid);
            if (p != null) {
                saveContext(p.getPcb());
                Kernel.getInstance().logOutput("✔ 进程 PID=" + endPid + " (" + p.getPcb().getName() + ") 结束，AX=" + p.getPcb().getAx());
                processManager.terminateProcess(endPid);
            }
        }

        // 3. 响应时间片到时钟中断：保存现场并轮转调度下一个进程
        if ((pending & PSW_TIME_INTERRUPT) != 0) {
            Process cur = processManager.getRunning();
            if (cur != null && cur.getPcb().getPid() != -1 && cur.getPcb().getTimeSlice() == 0) {
                saveContext(cur.getPcb());
                processManager.onTimeSliceEnd();
            }
        }
    }

    /**
     * 核心方法：执行一条 CPU 指令（执行前先查 PSW 3 个中断 bit）
     */
    public void executeOne()
    {
        // 1. 执行指令前先检查并处理 PSW 中断位
        handleInterrupts();

        // 2. 获取当前运行进程
        Process running = processManager.getRunning();
        if (running == null) {
            return;
        }

        PCB pcb = running.getPcb();

        // 闲逛进程 (PID = -1)：持续循环空转，绝不越界触发 end 结束刷屏
        if (pcb.getPid() == -1) {
            var idleExec = running.getExecutable();
            int len = (idleExec == null) ? 0 : idleExec.length();
            String idleInstr = "x=0";
            if (len > 0) {
                int idx = Math.floorMod(this.pc, len);
                idleInstr = idleExec.fetch(idx);
                this.pc = (idx + 1) % len;
            }
            this.ir = idleInstr;
            if ("x++".equals(idleInstr)) {
                this.ax = Math.min(255, this.ax + 1);
            } else if ("x--".equals(idleInstr)) {
                this.ax = Math.max(0, this.ax - 1);
            } else if (idleInstr.startsWith("x=")) {
                try {
                    this.ax = Math.max(0, Math.min(255, Integer.parseInt(idleInstr.substring(2))));
                } catch (Exception ignored) {}
            }
            saveContext(pcb);
            return;
        }

        // 3. 取指：优先从 512B 用户区字节数组读取 1 字节指令并解码
        String instr;
        if (pcb.getMemoryBlock() != null) {
            if (this.pc >= 0 && this.pc < pcb.getMemorySize()) {
                byte op = Kernel.getInstance().getMemoryManager().getMemory().read(pcb.getMemoryBlock().getStartAddress() + this.pc);
                instr = org.example.scau_os_simulation.process.Executable.decodeInstruction(op);
            } else {
                instr = "end";
            }
        } else {
            instr = running.getExecutable() == null ? "end" : running.getExecutable().fetch(this.pc);
        }
        this.ir = instr;

        // 4. 按指令类型执行
        // 4.1 end 软中断：置 PSW 的 end 中断位，由下一周期 CPU() 前置中断检查统一销毁与显示结果
        if (instr.startsWith("end"))
        {
            saveContext(pcb);
            synchronized (this) {
                this.pendingEndPid = pcb.getPid();
                this.psw |= PSW_END_INTERRUPT;
            }
            return;
        }

        // 4.2 赋值指令：x=NN（0..255）
        if (instr.contains("=") && instr.matches("[a-zA-Z]=\\d{1,3}"))
        {
            String num = instr.substring(instr.indexOf('=') + 1);
            try {
                this.ax = Math.max(0, Math.min(255, Integer.parseInt(num)));
            } catch (Exception ignored) {}
            advanceNormalInstruction(pcb);
            return;
        }

        // 4.3 自增指令：x++
        if (instr.endsWith("++"))
        {
            this.ax = Math.min(255, this.ax + 1);
            advanceNormalInstruction(pcb);
            return;
        }

        // 4.4 自减指令：x--
        if (instr.endsWith("--"))
        {
            this.ax = Math.max(0, this.ax - 1);
            advanceNormalInstruction(pcb);
            return;
        }

        // 4.5 设备请求指令：!A3、!B5 等（即使有空闲设备也必须阻塞）
        if (instr.matches("![ABC][1-9]"))
        {
            char dev = instr.charAt(1);
            int t = Integer.parseInt(instr.substring(2));
            DeviceType type = dev == 'A' ? DeviceType.A : (dev == 'B' ? DeviceType.B : DeviceType.C);

            // 阻塞前先推进 PC 并保存现场到 PCB，确保阻塞恢复后从下一条指令继续执行
            this.pc++;
            saveContext(pcb);

            // requestDevice 内部会调用 onProcessBlocked 完成阻塞与一次 scheduleNext（切新进程并恢复现场）
            deviceManager.requestDevice(pcb.getPid(), type, t);
            return;
        }

        // 4.6 信号量等待指令：wait(信号量名)
        if (instr.startsWith("wait(") && instr.endsWith(")"))
        {
            String semaphoreName = instr.substring(5, instr.length() - 1);
            boolean acquired = Kernel.getInstance().getSyncManager().wait(semaphoreName, pcb.getPid());
            if (!acquired)
            {
                pcb.setBlockReason("等待信号量:" + semaphoreName);
                saveContext(pcb);
                processManager.onProcessBlocked(pcb.getPid());
                return;
            }
            advanceNormalInstruction(pcb);
            return;
        }

        // 4.7 信号量释放指令：signal(信号量名)
        if (instr.startsWith("signal(") && instr.endsWith(")"))
        {
            String semaphoreName = instr.substring(7, instr.length() - 1);
            int awakenedPid = Kernel.getInstance().getSyncManager().signal(semaphoreName);
            if (awakenedPid != -1)
            {
                processManager.onDeviceComplete(awakenedPid);
            }
            advanceNormalInstruction(pcb);
            return;
        }

        // 4.8 默认操作
        advanceNormalInstruction(pcb);
    }

    private void advanceNormalInstruction(PCB pcb)
    {
        this.pc++;
        pcb.decTimeSlice();
        saveContext(pcb);
        if (pcb.getTimeSlice() == 0) {
            raiseInterrupt(PSW_TIME_INTERRUPT);
        }
    }
}