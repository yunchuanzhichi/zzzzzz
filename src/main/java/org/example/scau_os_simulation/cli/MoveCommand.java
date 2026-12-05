package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * PDF 可选命令：move 移动或重命名文件/目录
 */
@Command(name = "move", aliases = {"mv"}, description = "移动或重命名文件/目录")
public class MoveCommand implements Runnable
{
    @Parameters(index = "0", description = "源文件或目录路径")
    private String sourcePath;

    @Parameters(index = "1", description = "目标路径")
    private String destPath;

    @Override
    public void run()
    {
        ShellContext ctx = ShellContext.getInstance();
        String absSrc = ctx.resolvePath(sourcePath);
        String absDest = ctx.resolvePath(destPath);

        FileSystemManager fsm = Kernel.getInstance().getFileSystemManager();
        if (fsm.move(absSrc, absDest)) {
            Kernel.getInstance().printToTerminal("移动成功: " + absSrc + " -> " + absDest);
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("move 失败: " + (err.isEmpty() ? absSrc : err));
        }
    }
}
