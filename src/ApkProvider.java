package net.lumadsd.tv;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;

// Only the last verified APK can be opened. No paths or filenames come from callers.
public final class ApkProvider extends ContentProvider {
    static final String APK="application/vnd.android.package-archive";
    static Uri uri(Context c){return Uri.parse("content://"+c.getPackageName()+".updates/update.apk");}
    static File file(Context c){return new File(c.getCacheDir(),"update.apk");}
    public boolean onCreate(){return true;}
    public String getType(Uri uri){return uri(getContext()).equals(uri)?APK:null;}
    public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        if(!"r".equals(mode)||getType(uri)==null)throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(getContext()),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    public Cursor query(Uri u,String[] p,String s,String[] args,String sort){
        if(getType(u)==null)return null;
        if(p==null)p=new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE};
        MatrixCursor c=new MatrixCursor(p);
        MatrixCursor.RowBuilder row=c.newRow();
        for(String col:p)row.add(OpenableColumns.SIZE.equals(col)?Long.valueOf(file(getContext()).length()):
                OpenableColumns.DISPLAY_NAME.equals(col)?"update.apk":null);
        return c;
    }
    public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
    public int update(Uri u,ContentValues v,String s,String[] args){throw new UnsupportedOperationException();}
    public int delete(Uri u,String s,String[] args){throw new UnsupportedOperationException();}
}
