package cn.hongguo.tv.sign;

import android.content.Context;
import android.net.Uri;
import android.os.Process;
import org.json.JSONArray;
import java.io.File;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.InflaterInputStream;
import com.bytedance.mobsec.metasec.ml.MS;
import cn.hongguo.tv.account.DeviceIdentity;
import cn.hongguo.tv.account.DeviceRegistration;

/** Domestic SDK JNI adapter. Signs the actual request bytes; no native offsets or emulator. */
public final class RequestSigner {
    private static Context application;
    private static boolean loaded;
    private static long manager;
    private static boolean initialized;
    private static boolean failed;
    private static String initializedContext = "";
    private final Context context;
    private static String lastFailure = "";
    private static String initializationStage = "NOT_STARTED";
    private static boolean afterLoadHttpManager;
    private static boolean afterEnvironmentHttpManager;
    private static boolean afterSdkHttpManager;
    private static boolean environmentCompleted;
    private static boolean sdkInitializeAccepted;
    private static final String HEADER_PATTERN="X-(Argus|Gorgon|Helios|Khronos|Ladon|Medusa)";

    public RequestSigner(Context context){this.context=context.getApplicationContext();}
    public static synchronized void bind(Context context){application=context.getApplicationContext();}
    public static synchronized boolean isReady(){return loaded && hasUsableManager(initialized,manager,MS.sHttpManager);}
    public static synchronized String failureReason(){return failed?lastFailure:"";}
    public static synchronized String initializationStage(){return initializationStage;}
    public static synchronized Map<String,Boolean> initializationFlags(){
        Map<String,Boolean> flags=new LinkedHashMap<>();
        flags.put("afterLoadHttpManager",afterLoadHttpManager);
        flags.put("afterEnvironmentHttpManager",afterEnvironmentHttpManager);
        flags.put("afterSdkHttpManager",afterSdkHttpManager);
        flags.put("environmentCompleted",environmentCompleted);
        flags.put("sdkInitializeAccepted",sdkInitializeAccepted);
        flags.put("nativeLoaded",loaded);
        flags.put("sdkInitialized",initialized);
        flags.put("httpManagerPresent",MS.sHttpManager!=0L);
        return flags;
    }
    static boolean hasUsableManager(boolean sdkInitialized,long fallbackManager,long httpManager) {
        // 33554438 is the feature-hash ABI, not an alternative HTTP-header ABI.
        return sdkInitialized && httpManager!=0L;
    }

    enum ContextAction { REUSE, INITIALIZE, BLOCK }

    /**
     * A ready native session is process-wide. Once one identity context has
     * initialized successfully, another context must not reset the same SDK.
     */
    static ContextAction contextAction(String initializedContext, String requestContext, boolean ready) {
        if (initializedContext == null || initializedContext.isEmpty()) return ContextAction.INITIALIZE;
        if (!initializedContext.equals(requestContext)) return ContextAction.BLOCK;
        return ready ? ContextAction.REUSE : ContextAction.INITIALIZE;
    }

    /** Fixed diagnostic codes and messages only; request bytes and native exception text never escape. */
    public static final class SigningException extends IOException {
        private final String code;
        public SigningException(String code) {
            super(messageFor(code));
            this.code = recognized(code) ? code : "SIGN";
        }
        public String getCode() { return code; }
        private static boolean recognized(String code) {
            return "ABI_MISMATCH".equals(code) || "INTEGRITY".equals(code) || "LOAD".equals(code)
                    || "CONFIG".equals(code) || "INITIALIZE".equals(code) || "SIGN".equals(code)
                    || "CONTEXT".equals(code) || "CONTEXT_SWITCH".equals(code)
                    || "REQUEST".equals(code);
        }
        private static String messageFor(String code) {
            if ("ABI_MISMATCH".equals(code)) return "播放组件位数与当前进程不匹配";
            if ("INTEGRITY".equals(code)) return "播放组件校验失败，请更新应用";
            if ("LOAD".equals(code)) return "播放组件加载失败";
            if ("CONFIG".equals(code)) return "播放组件配置异常";
            if ("INITIALIZE".equals(code)) return "播放组件初始化失败";
            if ("CONTEXT".equals(code)) return "播放组件尚未就绪";
            if ("CONTEXT_SWITCH".equals(code)) return "播放组件上下文已锁定，请重启应用";
            if ("REQUEST".equals(code)) return "请求头格式不正确";
            return "内容验证暂不可用";
        }
    }

    public Map<String,String> sign(String url,Map<String,String> headers)throws IOException{
        return sign(url,headers,null);
    }
    public Map<String,String> sign(String url,Map<String,String> headers,byte[] body)throws IOException{
        return sign(url, headers, body, null);
    }
    /** A form request can pin the same tuple as its body even when the URL omits it. */
    public Map<String,String> sign(String url,Map<String,String> headers,byte[] body,String[] requestIdentity)throws IOException{
        // Identity initialization validates through this signer too. Never wait
        // for that future while holding the native dispatch monitor.
        String[] frozenIdentity=resolveRequestIdentity(url,requestIdentity);
        synchronized(RequestSigner.class){
            try{
                initialize(url, frozenIdentity);
                long httpManager=MS.sHttpManager;
                if(httpManager==0L)throw new SigningException("INITIALIZE");
                String[][] built=headerPairs(headers);
                Object result=ms.bd.c.m.a(50331649,0,httpManager,url,built[1]);
                if(!(result instanceof String[]))throw new SigningException("SIGN");
                String[] pairs=(String[])result;
                if((pairs.length&1)!=0)throw new SigningException("SIGN");
                Map<String,String> output=new LinkedHashMap<>();
                for(int i=0;i+1<pairs.length;i+=2){
                    String name=pairs[i],value=pairs[i+1];
                    String canonical=canonicalSecurityHeader(name);
                    if(canonical!=null && value!=null && !value.isEmpty()
                        && value.indexOf('\r')<0 && value.indexOf('\n')<0)output.put(canonical,value);
                }
                if(!output.containsKey("X-Argus")||!output.containsKey("X-Gorgon")||!output.containsKey("X-Khronos"))
                    throw new SigningException("SIGN");
                failed=false;lastFailure="";initializationStage="READY";
                return output;
            }catch(SigningException error){failed=true;lastFailure=error.getMessage();throw error;}
            catch(Throwable error){failed=true;lastFailure="内容验证暂不可用";throw new SigningException("SIGN");}
        }
    }

    private String[] resolveRequestIdentity(String url,String[] pinned)throws IOException {
        if(url==null)throw new SigningException("REQUEST");
        Uri uri=Uri.parse(url);
        String did=uri.getQueryParameter("device_id");
        String iid=uri.getQueryParameter("iid");
        String cdid=uri.getQueryParameter("cdid");
        if(did!=null&&!did.isEmpty()&&iid!=null&&!iid.isEmpty())
            return new String[]{did,iid,cdid==null?"":cdid};
        if(pinned!=null){
            if(pinned.length<3||pinned[0]==null||pinned[1]==null||pinned[2]==null
                    ||pinned[0].isEmpty()||pinned[1].isEmpty())throw new SigningException("REQUEST");
            return pinned.clone();
        }
        Context ctx=application!=null?application:context;
        if(ctx==null)throw new SigningException("CONTEXT");
        return DeviceIdentity.awaitReady(ctx);
    }

    static String canonicalSecurityHeader(String name) {
        if(name==null)return null;
        for(String suffix:new String[]{"Argus","Gorgon","Helios","Khronos","Ladon","Medusa"})
            if(("X-"+suffix).equalsIgnoreCase(name))return "X-"+suffix;
        return null;
    }

    private static final java.util.Set<String> SDK_HEADERS=new java.util.HashSet<>(java.util.Arrays.asList(
            "x-argus","x-gorgon","x-helios","x-khronos","x-ladon","x-medusa"));

    /** Flat name/value header list for the header-ABI call; SDK headers are excluded. */
    private static String[][] headerPairs(Map<String,String> source)throws IOException{
        java.util.LinkedHashMap<String,String> clean=new java.util.LinkedHashMap<>();
        for(Map.Entry<String,String> entry:source.entrySet()){
            String name=entry.getKey(),value=entry.getValue();
            if(name==null||value==null)continue;
            if(name.isEmpty())throw new SigningException("REQUEST");
            for(int ci=0;ci<name.length();ci++){char cc=name.charAt(ci);if(cc<0x21||cc>0x7e)throw new SigningException("REQUEST");}
            if(value.indexOf('\r')>=0||value.indexOf('\n')>=0)throw new SigningException("REQUEST");
            String canonical=name.toLowerCase(java.util.Locale.ROOT);
            if(SDK_HEADERS.contains(canonical))continue;
            clean.put(name,value);
        }
        String[] pairs=new String[clean.size()*2];
        int at=0;
        for(Map.Entry<String,String> entry:clean.entrySet()){
            pairs[at++]=entry.getKey();pairs[at++]=entry.getValue();
        }
        return new String[][]{{"count",String.valueOf(clean.size())},pairs};
    }

    private void initialize(String url,String[] pinnedIdentity)throws Exception{
        Context ctx=application!=null?application:context;
        if(ctx==null)throw new SigningException("CONTEXT");
        Uri uri=Uri.parse(url);
        String version=uri.getQueryParameter("version_name");
        String code=uri.getQueryParameter("version_code");
        String aid=uri.getQueryParameter("aid");
        String[] device=pinnedIdentity;
        if(device==null)throw new SigningException("REQUEST");
        if(device.length<3 || device[0].isEmpty() || device[1].isEmpty())throw new SigningException("REQUEST");
        MS.sVersion=versionOrDefault(version);
        MS.sVersionCode=versionCodeOrDefault(code);
        String requestContext=contextKey(aid==null?"8662":aid,device,MS.sVersion,MS.sVersionCode);
        File privateContext=new File(new File(ctx.getFilesDir(),"signer-contexts"),requestContext);
        if(!privateContext.isDirectory()&&!privateContext.mkdirs())throw new SigningException("CONTEXT");
        // JNI_OnLoad can ask for its files directory before SDK init runs.
        MS.sFilesDir=privateContext.getAbsolutePath();
        if(!loaded){
            initializationStage="LOAD";
            File library=new File(ctx.getApplicationInfo().nativeLibraryDir,"libhongguo_signer.so");
            // Device capabilities can list both ARM ABIs. Only the current process
            // determines which extracted library and integrity hash Android selected.
            boolean process64Bit=Process.is64Bit();
            NativeSignerLibrary.verify(library,process64Bit);
            MS.sContext=ctx;
            // 32 位签名 so 依赖系统 libstdc++；libc++_shared 只在 64 位包内。
            try {
                if(process64Bit)System.loadLibrary("c++_shared");
                System.load(library.getAbsolutePath());
            } catch (Throwable failure) {
                throw new SigningException("LOAD");
            }
            loaded=true;
        }
        afterLoadHttpManager=MS.sHttpManager!=0L;
        boolean ready=hasUsableManager(initialized,manager,MS.sHttpManager);
        ContextAction action=contextAction(initializedContext,requestContext,ready);
        if(action==ContextAction.REUSE)return;
        if(action==ContextAction.BLOCK){
            initializationStage="CONTEXT_MISMATCH";
            throw new SigningException("CONTEXT_SWITCH");
        }
        initialized=false;manager=0L;
        initializedContext="";
        environmentCompleted=false;sdkInitializeAccepted=false;
        afterEnvironmentHttpManager=false;afterSdkHttpManager=false;
        initializationStage="CONFIG";
        byte[] metadata;
        try(InputStream stream=new InflaterInputStream(ctx.getAssets().open("sdk-metadata.bin"))){
            ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] block=new byte[2048];int count;
            while((count=stream.read(block))>0){if(output.size()+count>16384)throw new SigningException("CONFIG");output.write(block,0,count);}
            metadata=output.toByteArray();
        } catch (Exception failure) {
            throw new SigningException("CONFIG");
        }
        try {
            JSONArray config=new JSONArray(new String(metadata,"UTF-8"));
            if(aid!=null&&!aid.equals(config.optString(0)))throw new SigningException("CONFIG");
            config.put(6,device[0]);config.put(8,device[1]);config.put(13,device[0]);
            // A failed previous initialization must not lend a stale callback
            // handle to this attempt. The SDK reports the new handle during init.
            MS.sHttpManager=0L;
            initializationStage="ENVIRONMENT";
            ms.bd.c.m.a(16777219,0,0L,null,ctx);
            environmentCompleted=true;
            afterEnvironmentHttpManager=MS.sHttpManager!=0L;
            initializationStage="SDK";
            if(!Boolean.TRUE.equals(ms.bd.c.m.a(67108865,0,0L,config.toString(),null)))
                throw new SigningException("INITIALIZE");
            sdkInitializeAccepted=true;
            afterSdkHttpManager=MS.sHttpManager!=0L;
            initializationStage="MANAGER";
            Object id=ms.bd.c.m.a(67108866,0,0L,null,null);
            long fallbackManager=id instanceof Long?((Long)id).longValue():0L;
            // ARM32 SDKs provide the HTTP manager callback but return null for
            // this optional fallback-manager operation. The signing path above
            // already uses that callback; requiring both handles rejects a ready SDK.
            if(!hasUsableManager(true,fallbackManager,MS.sHttpManager)){
                initializationStage="HTTP_CALLBACK_MISSING";
                throw new SigningException("INITIALIZE");
            }
            manager=fallbackManager;initialized=true;initializedContext=requestContext;failed=false;lastFailure="";
            initializationStage="READY";
        } catch (SigningException failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new SigningException("INITIALIZE");
        }
    }

    /** Align omitted URL version fields with the verified 74732 profile. */
    static String versionOrDefault(String version) {
        return version == null || version.isEmpty() ? DeviceRegistration.versionName() : version;
    }

    static int versionCodeOrDefault(String code) {
        if (code != null && !code.isEmpty()) {
            try { return Integer.parseInt(code); }
            catch (NumberFormatException ignored) { }
        }
        return DeviceRegistration.versionCodeInt();
    }

    /** An opaque directory key, never a printable device identity. */
    static String contextKey(String aid,String[] tuple,String version,int code)throws Exception {
        if(tuple==null||tuple.length<3)throw new IllegalArgumentException("Invalid signing context");
        String value=aid+"\u0000"+tuple[0]+"\u0000"+tuple[1]+"\u0000"+tuple[2]+"\u0000"+version+"\u0000"+code;
        byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes("UTF-8"));
        StringBuilder out=new StringBuilder(64);
        for(byte item:bytes)out.append(String.format(java.util.Locale.ROOT,"%02x",item&255));
        return out.toString();
    }
}
