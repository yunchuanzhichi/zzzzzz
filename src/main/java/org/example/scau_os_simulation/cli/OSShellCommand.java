package org.example.scau_os_simulation.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.HelpCommand;

/**
 * {@code OSShellCommand} 是 SCAU 操作系统模拟器命令行接口 (CLI) 的主入口点。
 * 它使用 Picocli 框架来定义和管理所有可用的子命令。
 * 当用户在模拟器终端中输入命令时，这个类负责解析并分派到相应的子命令处理器。
 */
@Command(name = "", // 根命令，没有特定的名称，直接作为 CLI 的入口。
        description = "SCAU OS 模拟器命令行接口", // CLI 的整体描述，会在帮助信息中显示。
        mixinStandardHelpOptions = true, // 自动添加 --help (-h) 和 --version (-V) 选项，方便用户查看帮助和版本信息。
        subcommands = {
                HelpCommand.class,           // Picocli 内置的帮助命令，用于显示其他命令的用法。
                TouchCommand.class,          // `create` (`touch`) 必做命令：创建新文件。
                DeleteFileCommand.class,     // `delete` (`del`) 必做命令：删除文件。
                TypeCommand.class,           // `type` 必做命令：显示文件内容。
                CopyCommand.class,           // `copy` 必做命令：复制文件。
                MakeDirectoryCommand.class,  // `mkdir` 必做命令：创建目录。
                RemoveDirectoryCommand.class,// `rmdir` 必做命令：删除空目录（非空报错）。
                ChangeDirectoryCommand.class,// `chdir` (`cd`) 可选命令：改变目录路径。
                RemoveCommand.class,         // `deldir` (`rm`) 可选命令：删除空/非空目录。
                MoveCommand.class,           // `move` (`mv`) 可选命令：移动或重命名文件/目录。
                ChangeAttributeCommand.class,// `change` (`attrib`) 可选命令：改变文件属性。
                FormatCommand.class,         // `format` 可选命令：格式化模拟磁盘。
                FdiskCommand.class,          // `fdisk` 可选命令：磁盘分区命令。
                CreateProcessCommand.class,  // `run` (`exec`) 命令：从可执行文件创建并运行进程。
                KillProcessCommand.class,    // `kill` 命令：终止指定进程。
                ListFilesCommand.class,      // `ls` 命令：列出当前目录的文件和子目录。
                PwdCommand.class,            // `pwd` 命令：显示当前工作目录。
                TreeCommand.class            // `tree` 命令：显示目录树。
        })
public class OSShellCommand implements Runnable
{
    @Override
    public void run()
    {
        // 当用户只输入了空命令（例如，直接回车）或者输入了无法被任何子命令识别的命令时，
        // Picocli 会调用这个根命令的 run 方法。
    }
}