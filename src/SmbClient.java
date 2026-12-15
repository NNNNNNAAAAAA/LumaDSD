package net.lumadsd.tv;

import java.util.Properties;
import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;

/** A BaseContext owns a transport pool and installs a process shutdown hook.
 * Keep one credential-free base, with a separate credentials wrapper per library. */
final class SmbClient {
    private static CIFSContext base;
    private static synchronized CIFSContext shared() throws Exception{
        if(base==null){
            Properties p=new Properties();
            p.setProperty("jcifs.smb.client.minVersion","SMB202");
            p.setProperty("jcifs.smb.client.maxVersion","SMB302");
            p.setProperty("jcifs.smb.client.connTimeout","5500");
            p.setProperty("jcifs.smb.client.responseTimeout","11000");
            p.setProperty("jcifs.smb.client.soTimeout","15000");
            p.setProperty("jcifs.resolveOrder","DNS");
            base=new BaseContext(new PropertyConfiguration(p));
        }
        return base;
    }
    static CIFSContext forLibrary(String login,String pass)throws Exception{
        if(login.isEmpty())return shared().withGuestCrendentials();
        String[] parts=login.split("\\\\",2);
        return shared().withCredentials(new NtlmPasswordAuthenticator(
            parts.length>1?parts[0]:"",parts[parts.length-1],pass));
    }
}
