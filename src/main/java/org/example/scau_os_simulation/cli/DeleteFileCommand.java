package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * 必做 CLI 命令：delete 删除文件（不用于删除目录）
 */
@Command(name = "delete", aliases = {"del"}, description = "删除文件")
public class DeleteFileCommand implements Runnable
{
    @Parameters(index = "0", description = "要删除的文件路径")
    private String path;

    @Override
    public void run()
    {
        String absolutePath = ShellContext.getInstance().resolvePath(path);
        FileSystemManager fsm = Kernel.getInstance().getFileSystemManager();
        if (fsm.deleteFile(absolutePath)) {
            Kernel.getInstance().printToTerminal("已删除文件: " + absolutePath);
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("delete 失败: " + (err.isEmpty() ? path : err));
        }
    }
}
