package org.example.scau_os_simulation.cli;

import org.example.scau_os_simulation.filesystem.FileSystem;
import org.example.scau_os_simulation.kernel.Kernel;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

import java.util.List;

/**
 * PDF 可选命令：fdisk 磁盘分区命令
 * 用法：
 * - fdisk / fdisk list          查看磁盘几何与分区表
 * - fdisk split <C区数据块数>    将 250 个数据块 (5..254) 切分为 C: 与 D: 两个分区（需先 format 清空数据）
 * - fdisk active <盘符>         设置活动主分区 (如 C: 或 D:)
 * - fdisk reset                 重置为默认单主分区 C: [5..254]
 */
@Command(name = "fdisk", description = "磁盘分区管理 (list | split <块数> | active <盘符> | reset)")
public class FdiskCommand implements Runnable
{
    @Parameters(index = "0", description = "操作: list / split / active / reset", defaultValue = "list")
    private String action;

    @Parameters(index = "1", description = "参数 (split 为 C: 块数，active 为盘符如 C:)", defaultValue = "")
    private String arg;

    @Override
    public void run()
    {
        FileSystem fs = Kernel.getInstance().getFileSystemManager().getFileSystem();
        String op = action == null ? "list" : action.trim().toLowerCase();

        switch (op) {
            case "list", "info", "show" -> printPartitions(fs);
            case "split" -> {
                if (arg == null || arg.trim().isEmpty()) {
                    Kernel.getInstance().printToTerminal("用法: fdisk split <C区数据块数(1..249)>");
                    return;
                }
                int blocks;
                try {
                    blocks = Integer.parseInt(arg.trim());
                } catch (NumberFormatException e) {
                    Kernel.getInstance().printToTerminal("fdisk 失败: 无效块数 '" + arg + "'");
                    return;
                }
                String err = fs.splitPartitions(blocks);
                if (err != null) {
                    Kernel.getInstance().printToTerminal("fdisk 失败: " + err);
                } else {
                    Kernel.getInstance().printToTerminal("fdisk 分区完成：");
                    printPartitions(fs);
                }
            }
            case "active" -> {
                if (arg == null || arg.trim().isEmpty()) {
                    Kernel.getInstance().printToTerminal("用法: fdisk active <盘符，如 C: 或 D:>");
                    return;
                }
                if (fs.setActivePartition(arg)) {
                    Kernel.getInstance().printToTerminal("已将活动分区切换为: " + arg.trim().toUpperCase());
                    printPartitions(fs);
                } else {
                    Kernel.getInstance().printToTerminal("fdisk 失败: 未找到分区 '" + arg + "'");
                }
            }
            case "reset" -> {
                String err = fs.resetPartitions();
                if (err != null) {
                    Kernel.getInstance().printToTerminal("fdisk 失败: " + err);
                } else {
                    Kernel.getInstance().printToTerminal("已恢复单主分区 C: [5..254]");
                    printPartitions(fs);
                }
            }
            default -> Kernel.getInstance().printToTerminal("未知 fdisk 子命令 '" + action + "'，可用操作: list | split <块数> | active <盘符> | reset");
        }
    }

    private void printPartitions(FileSystem fs)
    {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("模拟磁盘: %d 块 × %d B = %d B (FAT: 0..3, Root: 4, 数据区: 5..254, EOF: 255)\n",
                FileSystem.TOTAL_BLOCKS, FileSystem.BLOCK_SIZE, FileSystem.TOTAL_BYTES));
        sb.append("分区\t状态\t起始块\t结束块\t块数\t容量(B)");
        List<FileSystem.Partition> list = fs.getPartitions();
        for (FileSystem.Partition p : list) {
            sb.append(String.format("\n%s\t%s\t#%d\t#%d\t%d\t%d B",
                    p.getName(),
                    p.isActive() ? "活动(*)" : "普通",
                    p.getStartBlock(),
                    p.getEndBlock(),
                    p.getBlockCount(),
                    p.getByteSize()));
        }
        Kernel.getInstance().printToTerminal(sb.toString());
    }
}
