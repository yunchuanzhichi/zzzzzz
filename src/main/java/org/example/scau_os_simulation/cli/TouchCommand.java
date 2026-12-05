package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

@Command(name = "create", aliases = {"touch"}, description = "创建新文件")
public class TouchCommand implements Runnable
{
    @Parameters(index = "0", description = "文件名或路径")
    private String inputPath;

    @Override
    public void run()
    {
        String absolutePath = ShellContext.getInstance().resolvePath(inputPath);
        int lastSlash = absolutePath.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : absolutePath.substring(0, lastSlash);
        String fileName = absolutePath.substring(lastSlash + 1);

        var fsm = Kernel.getInstance().getFileSystemManager();
        var file = fsm.createFile(parentPath, fileName, 0);

        if (file != null)
        {
            Kernel.getInstance().printToTerminal("创建文件成功: " + absolutePath + " (首块=" + file.getStartBlock() + ", 占用=" + file.getSize() + " B)");
        } else
        {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("create 失败: " + (err.isEmpty() ? inputPath : err));
        }
    }
}