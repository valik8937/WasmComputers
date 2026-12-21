package com.example.wasmtest.computer;

import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Range I/O and typed error results on the virtual filesystem, ComputerFilesystem and FdTable. */
class VirtualFileSystemRangeTest {
    private static ComputerFilesystem filesystemWith(ComponentType... types) {
        ComputerFilesystem filesystem = new ComputerFilesystem();
        List<MountedDrive> drives = new ArrayList<>();
        int slot = ComputerCaseBlockEntity.SLOT_SSD;
        for (ComponentType type : types) {
            drives.add(new MountedDrive(slot++, type, new VirtualFileSystem(MountedDrive.capacityFor(type))));
        }
        filesystem.setDrives(drives);
        filesystem.setCwd(filesystem.homePath());
        return filesystem;
    }

    @Test
    void virtualFileSystemRangeReadAndWrite() {
        VirtualFileSystem fs = new VirtualFileSystem(1024);
        assertNull(fs.writeFile("/data.bin", "abcdefghij".getBytes(StandardCharsets.UTF_8)));

        VirtualFileSystem.RangeRead slice = fs.readRange("/data.bin", 3, 4);
        assertTrue(slice.ok());
        assertEquals("defg", new String(slice.data(), StandardCharsets.UTF_8));
        assertEquals(10, fs.size("/data.bin"));

        // In-place range write must not change the file size.
        assertNull(fs.writeRange("/data.bin", 2, "XYZ".getBytes(StandardCharsets.UTF_8)));
        assertEquals("abXYZfghij", new String(fs.readFile("/data.bin"), StandardCharsets.UTF_8));
        assertEquals(10, fs.size("/data.bin"));

        // Reading past EOF returns a short slice/empty slice, not an error.
        assertEquals("ij", new String(fs.readRange("/data.bin", 8, 100).data(), StandardCharsets.UTF_8));
        assertTrue(fs.readRange("/data.bin", 100, 5).ok());
        assertEquals(0, fs.readRange("/data.bin", 100, 5).data().length);

        // Extending with a range write zero-fills the gap.
        assertNull(fs.writeRange("/data.bin", 15, "!".getBytes(StandardCharsets.UTF_8)));
        assertEquals(16, fs.size("/data.bin"));
        byte[] extended = fs.readFile("/data.bin");
        assertArrayEqualsBytes("abXYZfghij".getBytes(StandardCharsets.UTF_8), Arrays.copyOf(extended, 10));
        for (int i = 10; i < 15; i++) {
            assertEquals(0, extended[i], "gap byte " + i);
        }
        assertEquals('!', extended[15]);

        assertEquals(HostAbi.ENOENT, fs.readRange("/missing", 0, 1).error().code());
        assertNull(fs.mkdir("/dir", false));
        assertEquals(HostAbi.EISDIR, fs.readRange("/dir", 0, 1).error().code());
        assertEquals(HostAbi.EISDIR,
                fs.writeRange("/dir", 0, new byte[]{1}).code());
        assertEquals(HostAbi.EINVAL,
                fs.readRange("/data.bin", -1, 1).error().code());
        assertEquals(HostAbi.EINVAL,
                fs.writeRange("/data.bin", -1, new byte[]{1}).code());
        assertEquals(HostAbi.EFBIG,
                fs.writeRange("/data.bin", VirtualFileSystem.MAX_FILE_SIZE, new byte[]{1}).code());

        VirtualFileSystem tiny = new VirtualFileSystem(10);
        assertNull(tiny.writeFile("/f", new byte[]{1, 2, 3, 4, 5, 6}));
        assertEquals(HostAbi.ENOSPC,
                tiny.writeRange("/f", 8, new byte[]{1, 2, 3}).code());
        assertEquals(6, tiny.size("/f"));
    }

    private static void assertArrayEqualsBytes(byte[] expected, byte[] actual) {
        assertTrue(Arrays.equals(expected, actual),
                "expected " + Arrays.toString(expected) + " but was " + Arrays.toString(actual));
    }

    @Test
    void computerFilesystemTypedResultsAndRangeIo() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);

        assertEquals(HostAbi.EROFS,
                filesystem.writeFileResult("/etc/hello", new byte[]{1}).code());
        assertEquals(HostAbi.EROFS,
                filesystem.mkdirResult("/usr/new", true).code());
        assertEquals(HostAbi.EEXIST,
                filesystem.mkdirResult("/mnt/ssd", false).code());
        assertEquals(HostAbi.EBUSY,
                filesystem.deleteResult("/mnt/ssd", false).code());
        assertEquals(HostAbi.EROFS,
                filesystem.deleteResult("/bin/hello.wat", true).code());
        assertEquals(HostAbi.ENOENT,
                filesystem.deleteResult("/mnt/ssd/missing", false).code());

        assertNull(filesystem.writeFileResult("/mnt/ssd/blob.bin", new byte[]{0, 1, 2, 3, 4, 5}));
        assertNull(filesystem.writeRange("/mnt/ssd/blob.bin", 2, new byte[]{9, 9}));
        ComputerFilesystem.RangeRead range = filesystem.readRange("/mnt/ssd/blob.bin", 1, 4);
        assertTrue(range.ok());
        assertTrue(Arrays.equals(new byte[]{1, 9, 9, 4}, range.data()));

        assertEquals(HostAbi.EROFS,
                filesystem.writeRange("/etc/hostname", 0, new byte[]{1}).code());
        assertEquals(HostAbi.ENOENT,
                filesystem.writeRange("/mnt/not-mounted/file", 0, new byte[]{1}).code());

        // System files support range reads through the same API.
        ComputerFilesystem.RangeRead system = filesystem.readRange("/bin/hello.wat", 0, 6);
        assertTrue(system.ok());
        assertEquals("(modul", new String(system.data(), StandardCharsets.UTF_8));
        assertEquals(HostAbi.EISDIR, filesystem.readRange("/bin", 0, 1).error().code());

        assertEquals(HostAbi.EEXIST,
                filesystem.mkdirResult("/mnt/ssd", false).code());
        assertNull(filesystem.mkdirResult("/mnt/ssd/newdir", false));
        assertNull(filesystem.mkdirResult("/mnt/ssd/newdir/child", false));
        assertEquals(HostAbi.ENOTEMPTY,
                filesystem.deleteResult("/mnt/ssd/newdir", false).code());
    }

    @Test
    void fdTableUsesRangeIoAndTypedErrors() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        FdTable table = new FdTable(filesystem);

        FdTable.OpenResult missing = table.openResult("missing.bin", FdTable.OPEN_READ);
        assertFalse(missing.ok());
        assertEquals(HostAbi.ENOENT, missing.error().code());

        assertNull(filesystem.mkdir("/mnt/ssd/dir", false));
        FdTable.OpenResult directory = table.openResult("dir", FdTable.OPEN_READ);
        assertFalse(directory.ok());
        assertEquals(HostAbi.EISDIR, directory.error().code());

        FdTable.OpenResult readOnly = table.openResult("/etc/hostname",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE);
        assertFalse(readOnly.ok());
        assertEquals(HostAbi.EROFS, readOnly.error().code());

        FdTable.OpenResult created = table.openResult("fd.bin",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE);
        assertTrue(created.ok());
        int fd = created.fd();

        FdTable.WriteResult write = table.writeResult(fd, "0123456789".getBytes(StandardCharsets.UTF_8));
        assertTrue(write.ok());
        assertEquals(10, write.written());

        // Random-access overwrite inside the existing size.
        FdTable.SeekResult seek = table.seekResult(fd, 3, FdTable.SEEK_SET);
        assertTrue(seek.ok());
        assertEquals(3, seek.position());
        assertEquals(3, table.writeResult(fd, "abc".getBytes(StandardCharsets.UTF_8)).written());
        assertEquals("012abc6789",
                new String(filesystem.readFile("/mnt/ssd/fd.bin"), StandardCharsets.UTF_8));

        assertTrue(table.seekResult(fd, 1, FdTable.SEEK_SET).ok());
        FdTable.ReadResult read = table.readResult(fd, 3);
        assertTrue(read.ok());
        assertEquals("12a", new String(read.data(), StandardCharsets.UTF_8));

        assertFalse(table.readResult(999, 1).ok());
        assertEquals(HostAbi.EBADF, table.readResult(999, 1).error().code());
        assertEquals(HostAbi.EBADF, table.writeResult(999, new byte[]{1}).error().code());

        assertNull(table.closeResult(fd));
        assertEquals(HostAbi.EBADF, table.closeResult(fd).code());
        assertEquals(HostAbi.EBADF, table.readResult(fd, 1).error().code());

        // A descriptor whose backing file disappeared is recreated by a write (legacy
        // whole-file semantics preserved by the range writer).
        FdTable.OpenResult again = table.openResult("gone.bin",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE);
        assertTrue(again.ok());
        assertNull(filesystem.deleteResult("/mnt/ssd/gone.bin", false));
        FdTable.WriteResult recreated = table.writeResult(again.fd(), "new".getBytes(StandardCharsets.UTF_8));
        assertTrue(recreated.ok(), recreated.error() == null ? "" : recreated.error().message());
        assertEquals("new", new String(filesystem.readFile("/mnt/ssd/gone.bin"), StandardCharsets.UTF_8));
    }

    @Test
    void closeOwnedByClosesOnlyDescriptorsOfOneProcess() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        FdTable table = new FdTable(filesystem);
        Object parent = new Object();
        Object child = new Object();

        FdTable.OpenResult parentFd = table.openResultLegacy("parent.bin",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE, parent);
        FdTable.OpenResult childFd = table.openResultLegacy("child.bin",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE, child);
        FdTable.OpenResult childFd2 = table.openResultLegacy("child2.bin",
                FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE, child);
        assertTrue(parentFd.ok());
        assertTrue(childFd.ok());
        assertTrue(childFd2.ok());
        assertEquals(3, table.size());

        assertEquals(2, table.closeOwnedBy(child));
        assertEquals(1, table.size());
        assertTrue(table.readResult(parentFd.fd(), 1).ok(), "parent descriptor must stay open");
        assertEquals(HostAbi.EBADF, table.readResult(childFd.fd(), 1).error().code());
        assertEquals(HostAbi.EBADF, table.readResult(childFd2.fd(), 1).error().code());
        assertEquals(0, table.closeOwnedBy(null));
    }
}
