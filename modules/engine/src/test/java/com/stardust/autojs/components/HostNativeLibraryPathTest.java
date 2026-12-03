package com.stardust.autojs.components;

import org.junit.Test;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.*;

public class HostNativeLibraryPathTest {
    private static final class Paths {
        private Object[] nativeLibraryPathElements;
        private List<File> nativeLibraryDirectories;
        Paths(Object element, File directory) {
            nativeLibraryPathElements=new Object[]{element}; nativeLibraryDirectories=Arrays.asList(directory);
        }
    }

    @Test public void appendsPlatformConstructedElementsAndPreservesExistingNativePaths() throws Exception {
        File component=new File("component/lib").getCanonicalFile();
        Object existing=new Object(), donated=new Object();
        Paths target=new Paths(existing,new File("system")), donor=new Paths(donated,component);
        Object systemElement=new Object();
        donor.nativeLibraryPathElements=new Object[]{donated,systemElement};
        try(HostNativeLibraryPath.Patch patch=HostNativeLibraryPath.merge(target,donor,component)) {
            assertArrayEquals(new Object[]{existing,donated},target.nativeLibraryPathElements);
            assertEquals(component,target.nativeLibraryDirectories.get(1));
            patch.commit();
        }
        assertArrayEquals(new Object[]{existing,donated},target.nativeLibraryPathElements);
        assertArrayEquals(new Object[]{donated,systemElement},donor.nativeLibraryPathElements);
    }

    @Test public void failedFindLibraryCanRollbackBothFieldsWithoutMutatingOriginalLists() throws Exception {
        File directory=new File("component/lib").getCanonicalFile();
        Paths target=new Paths(new Object(),new File("system")), donor=new Paths(new Object(),directory);
        Object[] originalElements=target.nativeLibraryPathElements;
        List<File> originalDirectories=target.nativeLibraryDirectories;
        try(HostNativeLibraryPath.Patch ignored=HostNativeLibraryPath.merge(target,donor,directory)) {
            assertNotSame(originalElements,target.nativeLibraryPathElements);
        }
        assertSame(originalElements,target.nativeLibraryPathElements);
        assertSame(originalDirectories,target.nativeLibraryDirectories);
        assertEquals(1,originalDirectories.size());
    }
}
