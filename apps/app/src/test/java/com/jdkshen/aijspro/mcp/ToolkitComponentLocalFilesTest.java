package com.jdkshen.aijspro.mcp;

import com.stardust.autojs.runtime.tool.ToolchainStore;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class ToolkitComponentLocalFilesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void inactiveOwnedVersionIsDiscoverableAndActuallyRemovable() throws Exception {
        File root = temp.newFolder();
        File version = metadata(root,"1.2.3","jadx","1.2.3");
        assertFalse(new ToolchainStore(root,"jadx").status().getBoolean("installed"));
        Files.write(new File(root,"active.json").toPath(),"broken".getBytes(StandardCharsets.UTF_8));
        JSONObject result = ToolkitComponentLocalFiles.inspect(root,"jadx");
        assertTrue(result.getBoolean("removable"));assertTrue(result.getBoolean("hasLocalFiles"));
        assertEquals("1.2.3",result.getJSONArray("localVersions").getString(0));
        assertEquals(1,new ToolchainStore(root,"jadx").remove().getInt("removedCount"));
        assertFalse(version.exists());
        assertFalse(ToolkitComponentLocalFiles.inspect(root,"jadx").getBoolean("removable"));
    }

    @Test public void foreignMismatchedAndMalformedMetadataAreNotClaimed() throws Exception {
        File root=temp.newFolder();
        File foreign=metadata(root,"1","apktool","1");
        File mismatched=metadata(root,"2","jadx","different");
        File malformed=metadata(root,"3","jadx","3");
        Files.write(new File(malformed,".toolchain.json").toPath(),"invalid".getBytes(StandardCharsets.UTF_8));
        JSONObject result=ToolkitComponentLocalFiles.inspect(root,"jadx");
        assertFalse(result.getBoolean("removable"));
        assertEquals(0,result.getJSONArray("localVersions").length());
        new ToolchainStore(root,"jadx").remove();
        assertTrue(foreign.isDirectory());assertTrue(mismatched.isDirectory());assertTrue(malformed.isDirectory());
    }

    @Test public void onlyReservedTemporaryPathsAreReportedAsCleanupCandidates() throws Exception {
        File root=temp.newFolder();
        File stage=new File(root,".stage-fixture");assertTrue(stage.mkdir());
        File download=new File(root,".download-fixture");assertTrue(download.createNewFile());
        File activeTemp=new File(root,".active-fixture.tmp");assertTrue(activeTemp.createNewFile());
        File unknown=new File(root,".active-user-data");assertTrue(unknown.createNewFile());
        JSONObject result=ToolkitComponentLocalFiles.inspect(root,"cpp");
        assertTrue(result.getBoolean("removable"));assertEquals(3,result.getJSONArray("localTemporaryPaths").length());
        assertEquals(3,new ToolchainStore(root).remove().getInt("cleanedTemporaryPaths"));
        assertTrue(unknown.isFile());
        assertFalse(ToolkitComponentLocalFiles.inspect(root,"cpp").getBoolean("hasLocalFiles"));
    }

    @Test public void payloadSizeDoesNotCausePayloadReadingOrTraversal() throws Exception {
        File root=temp.newFolder();File version=metadata(root,"v1","cpp","v1");
        try(RandomAccessFile payload=new RandomAccessFile(new File(version,"huge-compiler.bin"),"rw")) {
            payload.setLength(64L*1024*1024);
        }
        JSONObject result=ToolkitComponentLocalFiles.inspect(root,"cpp");
        assertTrue(result.getBoolean("removable"));assertFalse(result.getBoolean("localScanTruncated"));
        assertEquals(new File(version,".toolchain.json").length(),result.getInt("localMetadataBytes"));
    }

    @Test public void oversizedMetadataIsNotOwnedAndEntryBudgetIsReported() throws Exception {
        File root=temp.newFolder();File version=metadata(root,"oversized","cpp","oversized");
        try(RandomAccessFile file=new RandomAccessFile(new File(version,".toolchain.json"),"rw")){file.setLength(256*1024+1);}
        assertFalse(ToolkitComponentLocalFiles.inspect(root,"cpp").getBoolean("removable"));
        for(int i=0;i<270;i++)assertTrue(new File(new File(root,"versions"),"unknown-"+i).mkdir());
        JSONObject result=ToolkitComponentLocalFiles.inspect(root,"cpp");
        assertFalse(result.getBoolean("removable"));assertTrue(result.getBoolean("localScanTruncated"));
    }

    @Test public void symlinkedMetadataVersionAndRootsAreNeverFollowed() throws Exception {
        File outside=temp.newFolder();
        File owned=metadata(outside,"v1","jadx","v1");
        File root=temp.newFolder();File versions=new File(root,"versions");assertTrue(versions.mkdir());
        try { Files.createSymbolicLink(new File(versions,"v1").toPath(),owned.toPath()); }
        catch(Exception unavailable){Assume.assumeNoException(unavailable);}
        assertFalse(ToolkitComponentLocalFiles.inspect(root,"jadx").getBoolean("removable"));
        File direct=new File(versions,"v2");assertTrue(direct.mkdir());
        Files.createSymbolicLink(new File(direct,".toolchain.json").toPath(),new File(owned,".toolchain.json").toPath());
        assertFalse(ToolkitComponentLocalFiles.inspect(root,"jadx").getBoolean("removable"));
        File rootLink=new File(temp.newFolder(),"link");Files.createSymbolicLink(rootLink.toPath(),outside.toPath());
        assertFalse(ToolkitComponentLocalFiles.inspect(rootLink,"jadx").getBoolean("removable"));
        assertTrue(owned.isDirectory());
    }

    private File metadata(File root,String directory,String id,String version) throws Exception {
        File result=new File(new File(root,"versions"),directory);assertTrue(result.mkdirs());
        Files.write(new File(result,".toolchain.json").toPath(),new JSONObject().put("id",id)
                .put("version",version).toString().getBytes(StandardCharsets.UTF_8));
        return result;
    }
}
