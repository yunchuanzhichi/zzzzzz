package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * 必做 CLI 命令：rmdir 删除空目录（目录非空必须报错）
 */
@Command(name = "rmdir", description = "删除空目录（目录非空时报错）")
public class RemoveDirectoryCommand implements Runnable
{
    @Parameters(index = "0", description = "要删除的空目录路径")
    private String path;

    @Override
    public void run()
    {
        String absolutePath = ShellContext.getInstance().resolvePath(path);
        FileSystemManager fsm = Kernel.getInstance().getFileSystemManager();
        if (fsm.deleteEmptyDirectory(absolutePath)) {
            Kernel.getInstance().printToTerminal("已删除空目录: " + absolutePath);
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("rmdir 错误: " + (err.isEmpty() ? path : err));
        }
    }
}
