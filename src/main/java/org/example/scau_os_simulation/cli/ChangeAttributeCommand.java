package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.filesystem.Directory;
import org.example.scau_os_simulation.filesystem.FCB;
import org.example.scau_os_simulation.filesystem.File;
import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/**
 * PDF 可选命令：change 改变文件属性
 * 示例：change \doc\a.t +r  |  change \doc\a.t -r  |  change \doc\a.t ro
 */
@Command(name = "change", aliases = {"attrib"}, description = "改变文件属性 (+r/-r/+s/-s/+e/-e 或 ro/rw)")
public class ChangeAttributeCommand implements Runnable
{
    @Parameters(index = "0", description = "文件或目录路径")
    private String path;

    @Parameters(index = "1", description = "属性参数，如 +r/-r/+s/-s/+e/-e/ro/rw")
    private String attributeSpec;

    @Override
    public void run()
    {
        String absPath = ShellContext.getInstance().resolvePath(path);
        FileSystemManager fsm = Kernel.getInstance().getFileSystemManager();

        if (fsm.changeFileAttribute(absPath, attributeSpec)) {
            Object node = fsm.getObjectByPath(absPath);
            byte attr = (node instanceof File f) ? f.getAttribute() : ((Directory) node).getAttribute();
            Kernel.getInstance().printToTerminal("属性已更新: " + absPath + " [" + FCB.formatAttributes(attr) + "]");
        } else {
            String err = fsm.getLastError();
            Kernel.getInstance().printToTerminal("change 失败: " + (err.isEmpty() ? absPath : err));
        }
    }
}
