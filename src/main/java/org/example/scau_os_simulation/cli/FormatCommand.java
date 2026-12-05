package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.filesystem.FileSystem;
import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;

/**
 * PDF 可选命令：format 格式化模拟磁盘
 */
@Command(name = "format", description = "格式化模拟磁盘（清空数据区和目录树，保留 FAT/根目录/EOF 哨兵块）")
public class FormatCommand implements Runnable
{
    @Override
    public void run()
    {
        FileSystemManager fsm = Kernel.getInstance().getFileSystemManager();
        if (fsm.formatDisk()) {
            ShellContext.getInstance().setCurrentPath("/");
            FileSystem fs = fsm.getFileSystem();
            int freeBlocks = fs.getFreeDataBlocks();
            int freeBytes = freeBlocks * FileSystem.BLOCK_SIZE;
            Kernel.getInstance().printToTerminal(
                    "磁盘格式化完成：已清空所有文件与目录，当前可用数据块 " + freeBlocks + "/250 块 (" + freeBytes + " B)");
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("format 失败: " + (err.isEmpty() ? "未知错误" : err));
        }
    }
}
