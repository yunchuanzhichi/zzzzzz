package org.example.scau_os_simulation.filesystem;

import org.example.scau_os_simulation.kernel.FileSystemManager;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class FileSystemFatTest
{
    @Test
    public void testFatLayoutAllocationReallocationAndPersistence() throws Exception
    {
        Path tempDisk = Files.createTempFile("sim_os_disk_", ".bin");
        try {
            FileSystem fs = new FileSystem(tempDisk);

            // 1. 验证坑点1修正：256 块 * 64B = 16384B；FAT 占 0..3 块，根目录占 4 块，255 为 EOF 哨兵
            assertEquals(256, fs.getTotalBlocks());
            assertEquals(64, fs.getBlockSize());
            assertEquals(16384, fs.getTotalSize());
            assertEquals(6, fs.getUsedBlocks()); // 0..4 + 255
            assertEquals(250, fs.getFreeDataBlocks());

            int[] fat = fs.getFatSnapshot();
            for (int i = 0; i < 4; i++) {
                assertEquals(FileSystem.FAT_SYSTEM, fat[i]);
            }
            assertEquals(FileSystem.FAT_SYSTEM, fat[4]);
            assertEquals(FileSystem.FAT_EOF, fat[255]);

            // 2. 验证多块显式链接与持久化到 disk 文件
            byte[] payload150 = "A".repeat(150).getBytes(StandardCharsets.UTF_8);
            int start = fs.allocateChain(payload150, "big.txt");
            assertEquals(5, start);
            List<Integer> chain = fs.getBlockChain(start);
            assertEquals(List.of(5, 6, 7), chain);
            assertArrayEquals(payload150, fs.readChain(start, payload150.length));

            assertTrue(Files.exists(tempDisk));
            byte[] rawDisk = Files.readAllBytes(tempDisk);
            assertEquals(16384, rawDisk.length);
            int[] latestFat = fs.getFatSnapshot();
            for (int i = 0; i < 256; i++) {
                assertEquals((byte) (latestFat[i] & 0xFF), rawDisk[i]);
            }

            // 3. 验证写入重分配及磁盘满保护
            FileSystemManager fsm = new FileSystemManager(fs);
            File testFile = fsm.createFile("/user", "t.txt", 10);
            assertNotNull(testFile);
            byte[] small = "hello fat".getBytes(StandardCharsets.UTF_8);
            assertTrue(fsm.writeFileContent(testFile, small));
            assertArrayEquals(small, fs.readChain(testFile.getStartBlock(), testFile.getActualLength()));

            byte[] tooLarge = new byte[300 * 64];
            int oldStart = testFile.getStartBlock();
            assertFalse(fsm.writeFileContent(testFile, tooLarge));
            assertEquals(oldStart, testFile.getStartBlock());
            assertArrayEquals(small, fs.readChain(testFile.getStartBlock(), testFile.getActualLength()));

            // 4. 验证删除文件释放盘块
            int usedBeforeDelete = fs.getUsedBlocks();
            assertTrue(fsm.deletePath("/user/t.txt"));
            assertEquals(usedBeforeDelete - 1, fs.getUsedBlocks());
        } finally {
            Files.deleteIfExists(tempDisk);
        }
    }

    public static void main(String[] args) throws Exception
    {
        new FileSystemFatTest().testFatLayoutAllocationReallocationAndPersistence();
        System.out.println("FileSystemFatTest PASSED");
    }
}
