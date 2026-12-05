package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "deldir", aliases = {"rm"}, description = "删除目录（既可删除空目录又可删除非空目录）")
public class RemoveCommand implements Runnable
{
    @Parameters(index = "0", description = "目录路径")
    private String path;

    @Override
    public void run()
    {
        String absolutePath = ShellContext.getInstance().resolvePath(path);
        var fsm = Kernel.getInstance().getFileSystemManager();
        if (fsm.deleteDirectory(absolutePath)) {
            Kernel.getInstance().printToTerminal("删除目录成功: " + absolutePath);
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("deldir 失败: " + (err.isEmpty() ? path : err));
        }
    }
}