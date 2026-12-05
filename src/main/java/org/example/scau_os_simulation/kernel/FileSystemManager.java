package org.example.scau_os_simulation.kernel;

import org.example.scau_os_simulation.filesystem.Directory;
import org.example.scau_os_simulation.filesystem.FCB;
import org.example.scau_os_simulation.filesystem.File;
import org.example.scau_os_simulation.filesystem.FileSystem;
import org.example.scau_os_simulation.process.Executable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 文件系统管理器（FileSystemManager）
 * 核心职责：
 * 1. 管理文件/目录创建、删除、复制、读写及目录树结构
 * 2. 维护 8 字节 FCB 目录项、根目录固定块 8 项上限，并将目录项表持久化到模拟盘块
 * 3. 编译并存储 1 字节/条的 .e 可执行文件字节码到 FAT 盘块链，保证分配/回收记账严格一致
 */
public class FileSystemManager
{
    private final FileSystem fileSystem;
    private final Directory rootDirectory;
    private final List<Runnable> listeners = new ArrayList<>();
    private String lastError = "";

    public FileSystemManager(FileSystem fileSystem)
    {
        this.fileSystem = fileSystem;
        this.rootDirectory = new Directory("root");
        this.rootDirectory.setStartBlock(FileSystem.ROOT_DIR_BLOCK);

        // 初始化基础目录 /sys, /usr 与 /sys/exe（名称均符合 8 字节 FCB 3B 长度规范）
        Directory sysDir = allocateDirectoryNode(rootDirectory, "sys");
        allocateDirectoryNode(rootDirectory, "usr");

        if (sysDir != null) {
            byte[] kernelData = new byte[128];
            int startBlock = fileSystem.allocateChain(kernelData, "ker.s");
            if (startBlock != -1) {
                File kernelFile = new File("ker.s", kernelData);
                kernelFile.setStartBlock(startBlock);
                kernelFile.setAttribute((byte) (FCB.ATTR_FILE | FCB.ATTR_SYSTEM | FCB.ATTR_READ_ONLY));
                kernelFile.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);
                sysDir.addChild(kernelFile);
            }
            allocateDirectoryNode(sysDir, "exe");
            syncDirectoryBlock(sysDir);
        }
        syncDirectoryBlock(rootDirectory);
    }

    public synchronized String getLastError()
    {
        return lastError;
    }

    private void clearError()
    {
        this.lastError = "";
    }

    private Directory allocateDirectoryNode(Directory parent, String name)
    {
        int startBlock = fileSystem.allocateChain(new byte[0], name);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法分配目录盘块: " + name;
            return null;
        }
        Directory dir = new Directory(name);
        dir.setStartBlock(startBlock);
        parent.addChild(dir);
        syncDirectoryBlock(dir);
        return dir;
    }

    /**
     * 将目录下所有子节点的 8 字节 FCB 项序列化并写入目录所属盘块
     */
    private boolean syncDirectoryBlock(Directory dir)
    {
        if (dir == null) {
            return true;
        }
        List<Object> children = dir.getChildren();
        byte[] tableBytes = new byte[children.size() * FCB.FCB_SIZE];
        for (int i = 0; i < children.size(); i++) {
            byte[] entry = FCB.fromNode(children.get(i)).toBytes();
            System.arraycopy(entry, 0, tableBytes, i * FCB.FCB_SIZE, FCB.FCB_SIZE);
        }

        if (dir == rootDirectory) {
            fileSystem.writeFixedBlock(FileSystem.ROOT_DIR_BLOCK, tableBytes);
            return true;
        }

        int oldStart = dir.getStartBlock();
        int newStart = fileSystem.reallocateChain(oldStart, tableBytes, dir.getName());
        if (newStart == -1) {
            lastError = "磁盘空间不足，无法更新目录盘块: " + dir.getName();
            return false;
        }
        dir.setStartBlock(newStart);
        if (newStart != oldStart && dir.getParent() != null) {
            syncDirectoryBlock(dir.getParent());
        }
        return true;
    }

    private boolean canAddEntry(Directory parent)
    {
        if (parent == rootDirectory && parent.getChildren().size() >= Directory.ROOT_MAX_ENTRIES) {
            lastError = "根目录已满（固定 1 块，最多 " + Directory.ROOT_MAX_ENTRIES + " 个目录项）";
            return false;
        }
        return true;
    }

    // 监听器相关方法 ---
    public void addListener(Runnable listener) {
        this.listeners.add(listener);
    }

    private void notifyListeners() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    // --- 核心业务方法 ---
    public synchronized Object paste(Object source, String targetPath)
    {
        clearError();
        Directory targetDir = findDirectoryByPath(targetPath);
        if (targetDir == null) {
            lastError = "目标路径不存在: " + targetPath;
            return null;
        }
        if (!canAddEntry(targetDir)) {
            return null;
        }

        Object result = null;
        if (source instanceof File srcFile) {
            result = pasteFile(srcFile, targetDir);
        } else if (source instanceof Directory srcDir) {
            result = pasteDirectoryRecursive(srcDir, targetDir);
        }

        if (result != null) {
            notifyListeners();
        }
        return result;
    }

    private File pasteFile(File srcFile, Directory targetDir) {
        if (!canAddEntry(targetDir)) {
            return null;
        }
        byte[] srcData = readFileBytes(srcFile);
        String uniqueName = generateUniqueFcbName(targetDir, srcFile.getName(), false);
        if (uniqueName == null) {
            lastError = "无法为复制文件生成符合 8B FCB 长度的唯一名称: " + srcFile.getName();
            return null;
        }

        int startBlock = fileSystem.allocateChain(srcData, uniqueName);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法复制文件: " + srcFile.getName();
            return null;
        }

        File newFile = new File(uniqueName, srcData);
        newFile.setStartBlock(startBlock);
        newFile.setAttribute(srcFile.getAttribute());
        newFile.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);

        targetDir.addChild(newFile);
        if (!syncDirectoryBlock(targetDir)) {
            targetDir.removeChild(newFile);
            fileSystem.freeChain(startBlock);
            return null;
        }
        return newFile;
    }

    private Directory pasteDirectoryRecursive(Directory srcDir, Directory targetDir) {
        if (!canAddEntry(targetDir)) {
            return null;
        }
        String uniqueName = generateUniqueFcbName(targetDir, srcDir.getName(), true);
        if (uniqueName == null) {
            lastError = "无法为复制目录生成符合 8B FCB 长度的唯一名称: " + srcDir.getName();
            return null;
        }

        Directory newDir = allocateDirectoryNode(targetDir, uniqueName);
        if (newDir == null) {
            return null;
        }
        if (!syncDirectoryBlock(targetDir)) {
            targetDir.removeChild(newDir);
            fileSystem.freeChain(newDir.getStartBlock());
            return null;
        }

        for (Object child : srcDir.getChildren()) {
            if (child instanceof File childFile) {
                if (pasteFile(childFile, newDir) == null) {
                    deleteDirectoryRecursive(targetDir, newDir);
                    syncDirectoryBlock(targetDir);
                    return null;
                }
            } else if (child instanceof Directory childDir) {
                if (pasteDirectoryRecursive(childDir, newDir) == null) {
                    deleteDirectoryRecursive(targetDir, newDir);
                    syncDirectoryBlock(targetDir);
                    return null;
                }
            }
        }
        return newDir;
    }

    private String generateUniqueFcbName(Directory parent, String originalName, boolean isDir) {
        if (parent.findChild(originalName) == null) {
            String err = isDir ? FCB.validateDirectoryName(originalName) : FCB.validateFileName(originalName);
            if (err == null) {
                return originalName;
            }
        }

        String[] parts = isDir ? new String[]{originalName, ""} : FCB.splitName(originalName);
        String base = parts[0];
        String extSuffix = parts[1].isEmpty() ? "" : ("." + parts[1]);
        if (base.isEmpty()) {
            base = isDir ? "d" : "f";
        }

        for (int counter = 1; counter <= 99; counter++) {
            String suffix = Integer.toString(counter);
            int maxPrefix = FCB.MAX_NAME_BYTES - suffix.length();
            if (maxPrefix < 0) {
                continue;
            }
            String prefix = base.length() > maxPrefix ? base.substring(0, maxPrefix) : base;
            String candidate = prefix + suffix + extSuffix;
            String err = isDir ? FCB.validateDirectoryName(candidate) : FCB.validateFileName(candidate);
            if (err == null && parent.findChild(candidate) == null) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 创建普通文件（带 8B FCB 名称校验、根目录上限校验与空间记账）
     */
    public synchronized File createFile(String path, String name, int size) {
        clearError();
        String nameErr = FCB.validateFileName(name);
        if (nameErr != null) {
            lastError = nameErr;
            return null;
        }

        Directory parent = findDirectoryByPath(path);
        if (parent == null) {
            lastError = "父目录不存在: " + path;
            return null;
        }
        if (parent.findChild(name) != null) {
            lastError = "同名文件或目录已存在: " + name;
            return null;
        }
        if (!canAddEntry(parent)) {
            return null;
        }

        byte[] initialData = new byte[Math.max(0, size)];
        int startBlock = fileSystem.allocateChain(initialData, name);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法创建文件: " + name;
            return null;
        }

        File newFile = new File(name, initialData);
        newFile.setStartBlock(startBlock);
        newFile.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);
        parent.addChild(newFile);
        if (!syncDirectoryBlock(parent)) {
            parent.removeChild(newFile);
            fileSystem.freeChain(startBlock);
            return null;
        }

        notifyListeners();
        return newFile;
    }

    /**
     * 创建带文本内容的普通文件
     */
    public synchronized File createTextFile(String path, String name, String content) {
        clearError();
        String nameErr = FCB.validateFileName(name);
        if (nameErr != null) {
            lastError = nameErr;
            return null;
        }
        Directory parent = findDirectoryByPath(path);
        if (parent == null) {
            lastError = "父目录不存在: " + path;
            return null;
        }
        if (parent.findChild(name) != null) {
            lastError = "同名文件或目录已存在: " + name;
            return null;
        }
        if (!canAddEntry(parent)) {
            return null;
        }

        byte[] data = (content == null) ? new byte[0] : content.getBytes(StandardCharsets.UTF_8);
        int startBlock = fileSystem.allocateChain(data, name);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法创建文件: " + name;
            return null;
        }

        File newFile = new File(name, data);
        newFile.setStartBlock(startBlock);
        newFile.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);
        parent.addChild(newFile);
        if (!syncDirectoryBlock(parent)) {
            parent.removeChild(newFile);
            fileSystem.freeChain(startBlock);
            return null;
        }

        notifyListeners();
        return newFile;
    }

    /**
     * 从文件读取原始字节（优先从 FAT 盘块链读取）
     */
    public synchronized byte[] readFileBytes(File file) {
        if (file == null) {
            return new byte[0];
        }
        int len = file.getActualLength();
        if (len <= 0) {
            return new byte[0];
        }
        if (file.getStartBlock() >= FileSystem.DATA_START_BLOCK) {
            return fileSystem.readChain(file.getStartBlock(), len);
        }
        if (file.getContent() != null) {
            return Arrays.copyOf(file.getContent(), Math.min(len, file.getContent().length));
        }
        return new byte[0];
    }

    /**
     * 以可读文本形式读取文件（.e 可执行文件自动反汇编为指令文本，普通文件按 UTF-8 解码）
     */
    public synchronized String readFileAsText(File file) {
        if (file == null) {
            return "";
        }
        byte[] bytes = readFileBytes(file);
        if (file.isExecutable()) {
            return Executable.disassembleToText(bytes);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * 将编辑文本写回文件（.e 可执行文件自动编译为 1 字节/条机器码，普通文件按 UTF-8 编码）
     */
    public synchronized boolean writeFileFromText(File file, String text) {
        clearError();
        if (file == null) {
            lastError = "目标文件为空";
            return false;
        }
        byte[] data;
        if (file.isExecutable()) {
            try {
                data = Executable.compileText(text);
            } catch (IllegalArgumentException ex) {
                lastError = ex.getMessage();
                return false;
            }
        } else {
            data = (text == null) ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        }
        return writeFileContent(file, data);
    }

    /**
     * 写入原始字节内容并重分配 FAT 盘块链，同步更新所在目录的 8 字节 FCB（首块与长度）
     */
    public synchronized boolean writeFileContent(File file, byte[] newData) {
        clearError();
        if (file == null) {
            lastError = "目标文件为空";
            return false;
        }
        if ((file.getAttribute() & (FCB.ATTR_READ_ONLY | FCB.ATTR_SYSTEM)) != 0) {
            lastError = "文件具有只读/系统保护属性，禁止修改内容: " + file.getName();
            return false;
        }
        byte[] safeData = (newData == null) ? new byte[0] : newData;

        int newStart = fileSystem.reallocateChain(file.getStartBlock(), safeData, file.getName());
        if (newStart == -1) {
            lastError = "模拟磁盘空间不足（16KB / 256块），无法保存文件";
            return false;
        }

        file.setStartBlock(newStart);
        file.setContent(safeData);
        file.setAllocatedSize(fileSystem.getBlockChain(newStart).size() * FileSystem.BLOCK_SIZE);

        Directory parent = findParentDirectory(rootDirectory, file);
        if (parent != null) {
            syncDirectoryBlock(parent);
        }
        notifyListeners();
        return true;
    }

    /**
     * 创建目录（带 8B FCB 名称校验、根目录 8 项限制、重名校验与目录盘块持久化）
     */
    public synchronized Directory createDirectory(String path, String name) {
        clearError();
        String nameErr = FCB.validateDirectoryName(name);
        if (nameErr != null) {
            lastError = nameErr;
            return null;
        }

        Directory parent = findDirectoryByPath(path);
        if (parent == null) {
            lastError = "父目录不存在: " + path;
            return null;
        }
        if (parent.findChild(name) != null) {
            lastError = "同名文件或目录已存在: " + name;
            return null;
        }
        if (!canAddEntry(parent)) {
            return null;
        }

        Directory newDir = allocateDirectoryNode(parent, name);
        if (newDir == null) {
            return null;
        }
        if (!syncDirectoryBlock(parent)) {
            parent.removeChild(newDir);
            fileSystem.freeChain(newDir.getStartBlock());
            return null;
        }

        notifyListeners();
        return newDir;
    }

    /**
     * 删除单个文件（对应必做命令 delete；若目标为目录则报错拒绝）
     */
    public synchronized boolean deleteFile(String path) {
        clearError();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            lastError = "不能删除根目录";
            return false;
        }

        int lastSlash = path.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : path.substring(0, lastSlash);
        String name = (lastSlash < 0) ? path : path.substring(lastSlash + 1);

        Directory parent = findDirectoryByPath(parentPath);
        if (parent == null) {
            lastError = "路径不存在: " + path;
            return false;
        }
        Object target = parent.findChild(name);
        if (target == null) {
            lastError = "文件不存在: " + path;
            return false;
        }
        if (target instanceof Directory) {
            lastError = "目标 '" + path + "' 是目录，请使用 rmdir 删除空目录";
            return false;
        }

        File f = (File) target;
        if (isProtectedNode(f)) {
            lastError = "只读或系统受保护文件不允许删除（请先用 change 去除 R/S 属性）: " + path;
            return false;
        }

        parent.removeChild(f);
        fileSystem.freeChain(f.getStartBlock());
        syncDirectoryBlock(parent);
        notifyListeners();
        return true;
    }

    /**
     * 删除目录（对应可选命令 deldir：既可删空目录又可删非空目录；不可用于删文件）
     */
    public synchronized boolean deleteDirectory(String path) {
        clearError();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            lastError = "根目录不可删除";
            return false;
        }

        String normalized = path.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : normalized.substring(0, lastSlash);
        String name = (lastSlash < 0) ? normalized : normalized.substring(lastSlash + 1);

        Directory parent = findDirectoryByPath(parentPath);
        if (parent == null) {
            lastError = "目录不存在: " + path;
            return false;
        }
        Object target = parent.findChild(name);
        if (target == null) {
            lastError = "目录不存在: " + path;
            return false;
        }
        if (!(target instanceof Directory dir)) {
            lastError = "目标 '" + path + "' 不是目录，删除文件请使用 delete";
            return false;
        }
        if (containsProtectedNode(dir)) {
            lastError = "目录或其子项包含只读/系统保护属性，拒绝删除: " + path;
            return false;
        }

        boolean removed = deleteDirectoryRecursive(parent, dir);
        if (removed) {
            syncDirectoryBlock(parent);
            notifyListeners();
        }
        return removed;
    }

    /**
     * 删除空目录（对应必做命令 rmdir；目录非空时必须报错）
     */
    public synchronized boolean deleteEmptyDirectory(String path) {
        clearError();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            lastError = "根目录不可删除";
            return false;
        }

        int lastSlash = path.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : path.substring(0, lastSlash);
        String name = (lastSlash < 0) ? path : path.substring(lastSlash + 1);

        Directory parent = findDirectoryByPath(parentPath);
        if (parent == null) {
            lastError = "目录不存在: " + path;
            return false;
        }
        Object target = parent.findChild(name);
        if (target == null) {
            lastError = "目录不存在: " + path;
            return false;
        }
        if (!(target instanceof Directory dir)) {
            lastError = "目标 '" + path + "' 不是目录，请使用 delete 删除文件";
            return false;
        }
        if (!dir.getChildren().isEmpty()) {
            lastError = "目录非空，无法删除: " + path + " (包含 " + dir.getChildren().size() + " 项)";
            return false;
        }
        if (isProtectedNode(dir)) {
            lastError = "目录受只读/系统属性保护，拒绝删除: " + path;
            return false;
        }

        parent.removeChild(dir);
        fileSystem.freeChain(dir.getStartBlock());
        syncDirectoryBlock(parent);
        notifyListeners();
        return true;
    }

    /**
     * 删除指定路径的文件或递归删除目录（供 UI 批量删除与可选命令 deldir/rm 使用）
     */
    public synchronized boolean deletePath(String path) {
        clearError();
        if (path == null || path.equals("/") || path.isEmpty()) {
            lastError = "根目录不可删除";
            return false;
        }

        int lastSlash = path.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : path.substring(0, lastSlash);
        String name = (lastSlash < 0) ? path : path.substring(lastSlash + 1);

        Directory parent = findDirectoryByPath(parentPath);
        if (parent == null) {
            lastError = "路径不存在: " + path;
            return false;
        }
        Object target = parent.findChild(name);
        if (target == null) {
            lastError = "目标不存在: " + path;
            return false;
        }

        boolean success = false;
        if (target instanceof File f) {
            if (isProtectedNode(f)) {
                lastError = "只读或系统受保护文件不允许删除: " + path;
                return false;
            }
            parent.removeChild(f);
            fileSystem.freeChain(f.getStartBlock());
            success = true;
        } else if (target instanceof Directory dir) {
            if (containsProtectedNode(dir)) {
                lastError = "目录及其子项存在只读或系统受保护文件，无法删除: " + path;
                return false;
            }
            success = deleteDirectoryRecursive(parent, dir);
        }

        if (success) {
            syncDirectoryBlock(parent);
            notifyListeners();
        }
        return success;
    }

    private boolean deleteDirectoryRecursive(Directory parent, Directory target) {
        List<Object> children = new ArrayList<>(target.getChildren());
        for (Object child : children) {
            if (child instanceof File f) {
                target.removeChild(f);
                fileSystem.freeChain(f.getStartBlock());
            } else if (child instanceof Directory dir) {
                deleteDirectoryRecursive(target, dir);
            }
        }
        boolean removed = parent.removeChild(target);
        if (removed) {
            fileSystem.freeChain(target.getStartBlock());
        }
        return removed;
    }

    private boolean isProtectedNode(Object node) {
        if (node instanceof File f) {
            return (f.getAttribute() & (FCB.ATTR_READ_ONLY | FCB.ATTR_SYSTEM)) != 0;
        }
        if (node instanceof Directory d) {
            return (d.getAttribute() & (FCB.ATTR_READ_ONLY | FCB.ATTR_SYSTEM)) != 0;
        }
        return false;
    }

    private boolean containsProtectedNode(Directory dir) {
        if (isProtectedNode(dir)) {
            return true;
        }
        for (Object child : dir.getChildren()) {
            if (child instanceof File f && isProtectedNode(f)) {
                return true;
            }
            if (child instanceof Directory sub && containsProtectedNode(sub)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 移动或重命名文件/目录（对应可选命令 move）
     */
    public synchronized boolean move(String srcPath, String destPath) {
        clearError();
        if (srcPath == null || destPath == null || srcPath.isEmpty() || destPath.isEmpty()) {
            lastError = "源路径和目标路径不能为空";
            return false;
        }
        String normSrc = srcPath.replace('\\', '/');
        String normDest = destPath.replace('\\', '/');
        if ("/".equals(normSrc)) {
            lastError = "不能移动根目录";
            return false;
        }

        int srcSlash = normSrc.lastIndexOf('/');
        String srcParentPath = (srcSlash <= 0) ? "/" : normSrc.substring(0, srcSlash);
        String srcName = (srcSlash < 0) ? normSrc : normSrc.substring(srcSlash + 1);
        Directory srcParent = findDirectoryByPath(srcParentPath);
        if (srcParent == null) {
            lastError = "源路径不存在: " + srcPath;
            return false;
        }
        Object srcObj = srcParent.findChild(srcName);
        if (srcObj == null) {
            lastError = "源目标不存在: " + srcPath;
            return false;
        }
        if (isProtectedNode(srcObj)) {
            lastError = "源文件或目录具有只读/系统保护属性，无法移动: " + srcPath;
            return false;
        }

        Object existingDest = getObjectByPath(normDest);
        Directory targetParent;
        String targetName;

        if (existingDest instanceof Directory destDir) {
            targetParent = destDir;
            targetName = srcName;
        } else if (existingDest instanceof File) {
            lastError = "目标文件已存在（请先删除再移动）: " + destPath;
            return false;
        } else {
            int destSlash = normDest.lastIndexOf('/');
            String destParentPath = (destSlash <= 0) ? "/" : normDest.substring(0, destSlash);
            targetName = (destSlash < 0) ? normDest : normDest.substring(destSlash + 1);
            targetParent = findDirectoryByPath(destParentPath);
            if (targetParent == null) {
                lastError = "目标父目录不存在: " + destParentPath;
                return false;
            }
        }

        String nameErr = (srcObj instanceof Directory)
                ? FCB.validateDirectoryName(targetName)
                : FCB.validateFileName(targetName);
        if (nameErr != null) {
            lastError = nameErr;
            return false;
        }

        if (srcObj instanceof Directory srcDir && (targetParent == srcDir || isDescendant(srcDir, targetParent))) {
            lastError = "不能将目录移动到自身或其子目录下";
            return false;
        }
        if (srcParent == targetParent && srcName.equals(targetName)) {
            return true;
        }
        if (targetParent.findChild(targetName) != null) {
            lastError = "目标目录下已存在同名项: " + targetName;
            return false;
        }
        if (targetParent != srcParent && !canAddEntry(targetParent)) {
            return false;
        }

        // 执行节点迁移与重命名（同一盘内保留原 FAT 链，仅刷新父目录 FCB 盘块与块归属标签）
        srcParent.removeChild(srcObj);
        if (srcObj instanceof File f) {
            f.setName(targetName);
        } else if (srcObj instanceof Directory d) {
            d.setName(targetName);
        }
        targetParent.addChild(srcObj);

        if (!syncDirectoryBlock(targetParent)) {
            targetParent.removeChild(srcObj);
            if (srcObj instanceof File f) {
                f.setName(srcName);
            } else if (srcObj instanceof Directory d) {
                d.setName(srcName);
            }
            srcParent.addChild(srcObj);
            return false;
        }
        if (srcParent != targetParent) {
            syncDirectoryBlock(srcParent);
        }

        int startBlk = (srcObj instanceof File f) ? f.getStartBlock() : ((Directory) srcObj).getStartBlock();
        fileSystem.updateChainOwner(startBlk, targetName);
        notifyListeners();
        return true;
    }

    private boolean isDescendant(Directory ancestor, Directory candidate) {
        Directory cur = candidate;
        while (cur != null) {
            if (cur == ancestor) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    /**
     * 修改文件或目录属性（对应可选命令 change）
     * 支持增量标记 (+r/-r/+s/-s/+e/-e) 或快捷模式 (ro/r/rw/normal)
     */
    public synchronized boolean changeFileAttribute(String path, String attrSpec) {
        clearError();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            lastError = "不支持修改根目录属性";
            return false;
        }
        if (attrSpec == null || attrSpec.trim().isEmpty()) {
            lastError = "请指定属性修改参数（如 +r / -r / +s / -s / +e / -e / ro / rw）";
            return false;
        }

        String normalized = path.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : normalized.substring(0, lastSlash);
        String name = (lastSlash < 0) ? normalized : normalized.substring(lastSlash + 1);
        Directory parent = findDirectoryByPath(parentPath);
        if (parent == null) {
            lastError = "路径不存在: " + path;
            return false;
        }
        Object target = parent.findChild(name);
        if (target == null) {
            lastError = "文件或目录不存在: " + path;
            return false;
        }

        byte currentAttr = (target instanceof File f) ? f.getAttribute() : ((Directory) target).getAttribute();
        byte updatedAttr = currentAttr;
        String[] tokens = attrSpec.trim().split("[,\\s]+");

        for (String rawToken : tokens) {
            if (rawToken.isEmpty()) continue;
            String token = rawToken.toLowerCase();
            switch (token) {
                case "+r" -> updatedAttr |= FCB.ATTR_READ_ONLY;
                case "-r" -> updatedAttr &= ~FCB.ATTR_READ_ONLY;
                case "+s" -> updatedAttr |= FCB.ATTR_SYSTEM;
                case "-s" -> updatedAttr &= ~FCB.ATTR_SYSTEM;
                case "+e" -> {
                    if (!(target instanceof File)) {
                        lastError = "目录不支持设置可执行属性 (+e)";
                        return false;
                    }
                    updatedAttr |= FCB.ATTR_EXEC;
                }
                case "-e" -> updatedAttr &= ~FCB.ATTR_EXEC;
                case "r", "ro", "readonly" -> updatedAttr |= FCB.ATTR_READ_ONLY;
                case "rw", "n", "normal" -> updatedAttr &= ~(FCB.ATTR_READ_ONLY | FCB.ATTR_SYSTEM);
                default -> {
                    lastError = "未知属性标记: " + rawToken + "（支持 +r/-r/+s/-s/+e/-e/ro/rw）";
                    return false;
                }
            }
        }

        if (target instanceof File f) {
            f.setAttribute(updatedAttr);
        } else if (target instanceof Directory d) {
            d.setAttribute(updatedAttr);
        }
        syncDirectoryBlock(parent);
        notifyListeners();
        return true;
    }

    /**
     * 格式化模拟磁盘（对应可选命令 format：清空所有数据区盘块与目录树，恢复空盘状态）
     */
    public synchronized boolean formatDisk() {
        clearError();
        rootDirectory.getChildren().clear();
        fileSystem.formatDisk();
        syncDirectoryBlock(rootDirectory);
        notifyListeners();
        return true;
    }

    public Directory getDirectory(String path) {
        return findDirectoryByPath(path);
    }

    private Directory findDirectoryByPath(String path) {
        if (path == null || path.equals("/") || path.isEmpty()) return rootDirectory;

        String normalized = path.replace('\\', '/');
        String[] parts = normalized.split("/");
        Directory current = rootDirectory;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            boolean found = false;

            for (Object child : current.getChildren()) {
                if (child instanceof Directory d && d.getName().equals(part)) {
                    current = d;
                    found = true;
                    break;
                }
            }

            if (!found) return null;
        }
        return current;
    }

    private Directory findParentDirectory(Directory current, Object target) {
        for (Object child : current.getChildren()) {
            if (child == target) {
                return current;
            }
            if (child instanceof Directory subDir) {
                Directory found = findParentDirectory(subDir, target);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * 编译指令列表为 1 字节/条机器码并写入模拟磁盘，创建可执行文件 (.e)
     */
    public synchronized File createExecutable(String path, String name, List<String> instructions) {
        clearError();
        String nameErr = FCB.validateFileName(name);
        if (nameErr != null) {
            lastError = nameErr;
            return null;
        }

        Directory parent = findDirectoryByPath(path);
        if (parent == null) {
            lastError = "父目录不存在: " + path;
            return null;
        }
        if (parent.findChild(name) != null) {
            lastError = "同名文件已存在: " + name;
            return null;
        }
        if (!canAddEntry(parent)) {
            return null;
        }

        byte[] data;
        try {
            data = Executable.compile(instructions);
        } catch (IllegalArgumentException ex) {
            lastError = ex.getMessage();
            return null;
        }

        int startBlock = fileSystem.allocateChain(data, name);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法创建可执行文件: " + name;
            return null;
        }

        File f = new File(name, data);
        f.setStartBlock(startBlock);
        f.setAttribute((byte) (FCB.ATTR_FILE | FCB.ATTR_EXEC));
        f.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);
        parent.addChild(f);
        if (!syncDirectoryBlock(parent)) {
            parent.removeChild(f);
            fileSystem.freeChain(startBlock);
            return null;
        }

        notifyListeners();
        return f;
    }

    /**
     * 从 Executable 对象创建可执行文件（直接复用其编译后 1B/条 字节码）
     */
    public synchronized File createExecutable(String path, String name, Executable exec) {
        clearError();
        if (exec == null) {
            lastError = "可执行对象为空";
            return null;
        }
        String nameErr = FCB.validateFileName(name);
        if (nameErr != null) {
            lastError = nameErr;
            return null;
        }
        Directory parent = findDirectoryByPath(path);
        if (parent == null) {
            lastError = "父目录不存在: " + path;
            return null;
        }
        if (parent.findChild(name) != null) {
            lastError = "同名文件已存在: " + name;
            return null;
        }
        if (!canAddEntry(parent)) {
            return null;
        }

        byte[] data = exec.getBytecode();
        int startBlock = fileSystem.allocateChain(data, name);
        if (startBlock == -1) {
            lastError = "磁盘空间不足，无法创建可执行文件: " + name;
            return null;
        }

        File f = new File(name, data);
        f.setStartBlock(startBlock);
        f.setAttribute((byte) (FCB.ATTR_FILE | FCB.ATTR_EXEC));
        f.setAllocatedSize(fileSystem.getBlockChain(startBlock).size() * FileSystem.BLOCK_SIZE);
        parent.addChild(f);
        if (!syncDirectoryBlock(parent)) {
            parent.removeChild(f);
            fileSystem.freeChain(startBlock);
            return null;
        }

        notifyListeners();
        return f;
    }

    /**
     * 从磁盘 FAT 盘块链直接加载 1 字节/条的 Executable
     */
    public synchronized Executable loadExecutable(String path) {
        File f = getFileByPath(path);
        if (f == null) return null;
        byte[] bytes = readFileBytes(f);
        return Executable.fromBytecode(bytes);
    }

    public synchronized File getFileByPath(String path) {
        if (path == null || path.isEmpty() || !path.contains("/")) {
            if (path == null || path.isEmpty()) return null;
            path = path.replace('\\', '/');
            if (!path.contains("/")) return null;
        }
        String normalized = path.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String parentPath = (lastSlash <= 0) ? "/" : normalized.substring(0, lastSlash);
        String fileName = normalized.substring(lastSlash + 1);

        Directory dir = findDirectoryByPath(parentPath);
        if (dir == null) return null;

        Object child = dir.findChild(fileName);
        return (child instanceof File) ? (File) child : null;
    }

    public synchronized Object getObjectByPath(String path) {
        if (path == null || path.isEmpty()) return null;
        String normalized = path.replace('\\', '/');
        if (normalized.equals("/")) return rootDirectory;
        Directory dir = findDirectoryByPath(normalized);
        if (dir != null) return dir;
        return getFileByPath(normalized);
    }

    public synchronized Directory getRootDirectory() { return rootDirectory; }

    public synchronized FileSystem getFileSystem() { return fileSystem; }
}
