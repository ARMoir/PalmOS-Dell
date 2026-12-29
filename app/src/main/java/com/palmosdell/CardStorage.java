package com.palmosdell;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Copy a disk image without altering the source or replacing a partial destination. */
final class CardStorage {
    static void copyImage(File source, File dest) throws IOException {
        if (source.getCanonicalFile().equals(dest.getCanonicalFile())) return;
        long size=source.length();
        if(size<=0 || size>VirtualCard.MAX_BYTES || size%512!=0)
            throw new IOException("Invalid or missing card image");
        File parent=dest.getParentFile();
        if(parent==null || !parent.isDirectory() || !parent.canWrite())
            throw new IOException("Storage not available");
        File tmp=File.createTempFile("card-copy-", ".tmp", parent);
        try {
            try(FileInputStream in=new FileInputStream(source); FileOutputStream out=new FileOutputStream(tmp)) {
                byte[] buf=new byte[65536]; long total=0; int n;
                while((n=in.read(buf))!=-1) {
                    total+=n;
                    if(total>size) throw new IOException("Image changed during copy");
                    out.write(buf,0,n);
                }
                if(total!=size) throw new IOException("Incomplete card copy");
                out.getFD().sync();
            }
            if(!tmp.renameTo(dest)) throw new IOException("Cannot finalize card image");
        } finally {tmp.delete();}
    }
}
