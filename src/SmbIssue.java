package net.lumadsd.tv;

import java.io.*;
import java.net.*;
import jcifs.smb.*;
import jcifs.util.transport.ConnectionTimeoutException;
import jcifs.util.transport.RequestTimeoutException;

/** Only fixed labels may be shown or retained. SMB exception messages can contain private paths. */
enum SmbIssue {
    DENIED("访问被拒绝，请检查账号和权限"),
    MISSING("找不到音乐文件，请检查路径或重新扫描"),
    SHARE("找不到共享，请检查共享名"),
    TIMEOUT("超时，请检查网络和共享响应"),
    HOST("无法解析主机名，请检查地址和网络"),
    NETWORK("无法连接服务器，请检查网络或 VPN"),
    OTHER("失败，请检查连接和共享");

    private final String label;
    SmbIssue(String label){this.label=label;}
    String browse(boolean shares){
        if(this==DENIED)return "请检查账号、密码或共享权限";
        if(shares)return "无法列出共享，请检查连接或填 主机/共享名";
        if(this==MISSING)return "找不到目录，请检查路径";
        if(this==TIMEOUT)return "连接超时，请检查网络和共享响应";
        if(this==OTHER)return "请检查服务器地址、共享路径与网络";
        return label;
    }
    String message(boolean opening,boolean retried){
        if(this==DENIED||this==MISSING||this==SHARE)return "SMB "+label;
        return "SMB "+(opening?"打开音轨":retried?"读取中断，重连":"读取音轨")+label;
    }
    static SmbIssue of(Throwable e){
        SmbIssue issue=OTHER;
        for(int i=0;e!=null&&i<12;i++,e=e.getCause()){
            if(e instanceof SmbAuthException)return DENIED;
            if(e instanceof FileNotFoundException)return MISSING;
            if(e instanceof SmbException){
                switch(((SmbException)e).getNtStatus()){
                    case NtStatus.NT_STATUS_ACCESS_DENIED:
                    case NtStatus.NT_STATUS_LOGON_FAILURE:return DENIED;
                    case NtStatus.NT_STATUS_BAD_NETWORK_NAME:return SHARE;
                    case NtStatus.NT_STATUS_NO_SUCH_FILE:
                    case NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND:
                    case NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND:return MISSING;
                }
            }
            if(e instanceof SocketTimeoutException||e instanceof RequestTimeoutException||
                e instanceof ConnectionTimeoutException)return TIMEOUT;
            if(e instanceof UnknownHostException)return HOST;
            if(e instanceof ConnectException||e instanceof NoRouteToHostException)issue=NETWORK;
        }
        return issue;
    }
}
