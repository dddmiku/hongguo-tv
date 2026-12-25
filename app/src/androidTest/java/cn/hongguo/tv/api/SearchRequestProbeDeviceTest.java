package cn.hongguo.tv.api;

import android.os.Bundle;
import android.test.InstrumentationTestCase;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import org.json.JSONObject;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.net.Http;

/** Read-only parameter comparison; reports structure and business codes only. */
public final class SearchRequestProbeDeviceTest extends InstrumentationTestCase {
    @SuppressWarnings("unchecked")
    public void testSearchBusinessContractComparison() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
        assertFalse(Account.load(context).loggedIn());
        Api api = new Api(context);
        Method buildUrl = Api.class.getDeclaredMethod("url", String.class, Map.class);
        Method buildHeaders = Api.class.getDeclaredMethod("headers", boolean.class);
        Field signing = Api.class.getDeclaredField("signerAdapter");
        buildUrl.setAccessible(true); buildHeaders.setAccessible(true); signing.setAccessible(true);
        int successes = 0;
        for (String variant : new String[]{"current-contract", "count-twenty", "manifest-version", "unsigned", "aligned-version"}) {
            Map<String,String> query = SearchProtocol.query("重生", "0", "", "");
            if ("count-twenty".equals(variant)) query.put("count", "20");
            if ("manifest-version".equals(variant)) query.put("manifest_version_code", "74732");
            if ("aligned-version".equals(variant)) {
                query.put("version_code", "74732"); query.put("version_name", "7.4.7.32");
                query.put("update_version_code", "74732");
            }
            String url = (String) buildUrl.invoke(api, "/reading/bookapi/search/tab/v", query);
            Bundle status = new Bundle(); status.putString("contractVariant", variant);
            try {
                Http.Response reply = Http.get(url, (Map<String,String>) buildHeaders.invoke(api, false),
                        "unsigned".equals(variant) ? null : (Http.Signer) signing.get(api));
                status.putInt("httpStatus", reply.code);
                status.putInt("bodyBytes", reply.body == null ? 0 : reply.body.length());
                JSONObject body = new JSONObject(reply.body);
                status.putInt("businessCode", body.optInt("code", -1));
                status.putInt("tabs", body.optJSONArray("search_tabs") == null ? 0 : body.optJSONArray("search_tabs").length());
                status.putBoolean("hasData", body.has("data"));
                String message = body.optString("message", body.optString("msg", "")).toLowerCase(java.util.Locale.ROOT);
                status.putBoolean("mentionsVerification", message.matches(".*(risk|captcha|verify|blocked|风控|验证|频繁).*"));
                status.putBoolean("mentionsParameters", message.matches(".*(param|invalid|参数).*"));
                status.putBoolean("mentionsFailure", message.matches(".*(fail|error|失败|错误).*"));
                if (body.optInt("code", -1) == 0) successes++;
            } catch (Exception failure) { status.putString("failureType", failure.getClass().getSimpleName()); }
            getInstrumentation().sendStatus(2, status);
        }
        assertTrue("No bounded business-contract comparison restored search", successes > 0);
    }

    public void testSearchWithCompleteNativeCertificateEnvironment() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
        assertFalse(Account.load(context).loggedIn());
        assertFalse("Run this comparison in a fresh instrumentation process",
                cn.hongguo.tv.sign.RequestSigner.isReady());
        try (InputStream stream = context.getAssets().open("signer-cert.bin");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] block = new byte[2048]; int count;
            while ((count = stream.read(block)) != -1) bytes.write(block, 0, count);
            com.bytedance.mobsec.metasec.ml.MS.sCert = bytes.toByteArray();
        }
        assertTrue(com.bytedance.mobsec.metasec.ml.MS.sCert.length > 0);
        JSONObject response = new Api(context).search("重生");
        reportSearch("complete-certificate", response);
        assertEquals("A complete native certificate environment did not restore search", 0, response.optInt("code", -1));
    }

    public void testSearchQueryComparison() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
        assertFalse(Account.load(context).loggedIn());
        Api api = new Api(context);
        java.util.List<Api.Series> catalog = api.browse(0, "", "hot_score", 0, 2).items;
        assertFalse("A live catalog candidate is required for the exact-title comparison", catalog.isEmpty());
        String[] labels = {"generic-query", "second-generic-query", "exact-live-title"};
        String[] queries = {"重生", "爱情", catalog.get(0).title};
        int success = 0;
        for (int index = 0; index < labels.length; index++) {
            JSONObject response = api.search(queries[index]);
            reportSearch(labels[index], response);
            if (response.optInt("code", -1) == 0) success++;
        }
        assertTrue("No generic or exact live title search succeeded", success > 0);
    }

    private void reportSearch(String label, JSONObject body) {
        Bundle report = new Bundle();
        report.putString("searchComparison", label);
        report.putInt("businessCode", body.optInt("code", -1));
        report.putInt("tabs", body.optJSONArray("search_tabs") == null ? 0 : body.optJSONArray("search_tabs").length());
        String message = body.optString("message", body.optString("msg", ""));
        if (message.matches("[A-Z_ ]{1,80}")) report.putString("safeMessage", message);
        getInstrumentation().sendStatus(2, report);
    }

    @SuppressWarnings("unchecked")
    public void testSearchTransportComparison() throws Exception {
        Context context = getInstrumentation().getTargetContext();
        assertTrue(context.getPackageName().endsWith(".qa"));
        assertFalse(Account.load(context).loggedIn());
        Api api = new Api(context);
        Method buildUrl = Api.class.getDeclaredMethod("url", String.class, Map.class);
        buildUrl.setAccessible(true);
        Method buildHeaders = Api.class.getDeclaredMethod("headers", boolean.class);
        buildHeaders.setAccessible(true);
        Field signing = Api.class.getDeclaredField("signerAdapter"); signing.setAccessible(true);
        JSONObject bundled;
        try (InputStream stream = context.getAssets().open("device.json"); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] data = new byte[2048]; int count;
            while ((count = stream.read(data)) > 0) out.write(data, 0, count);
            bundled = new JSONObject(out.toString("UTF-8"));
        }
        String[] identity = cn.hongguo.tv.account.DeviceIdentity.load(context);
        Bundle identityStatus = new Bundle();
        identityStatus.putBoolean("deviceMatchesBundled", bundled.optString("device_id").equals(identity[0]));
        identityStatus.putBoolean("iidMatchesBundled", bundled.optString("iid").equals(identity[1]));
        identityStatus.putBoolean("cdidMatchesBundled", bundled.optString("cdid").equals(identity[2]));
        getInstrumentation().sendStatus(2, identityStatus);
        int successful = 0;
        for (String variant : new String[]{"baseline", "content-type", "signed-identity", "host-b", "host-c"}) {
            Map<String,String> query = SearchProtocol.query("重生", "0", "", "");
            String url = (String) buildUrl.invoke(api, "/reading/bookapi/search/tab/v", query);
            if (variant.startsWith("host-")) url = url.replace("sinfonlinea.", "sinfonline" + variant.substring(5) + ".");
            Map<String,String> headers = (Map<String,String>) buildHeaders.invoke(api, false);
            if ("content-type".equals(variant)) headers.put("content-type", "application/json; charset=utf-8");
            if ("signed-identity".equals(variant)) headers.put("accept-encoding", "identity");
            Bundle status = new Bundle(); status.putString("transportVariant", variant);
            try {
                Http.Response response = Http.get(url, headers, (Http.Signer) signing.get(api));
                status.putInt("httpStatus", response.code);
                JSONObject body = new JSONObject(response.body);
                status.putInt("businessCode", body.optInt("code", -1));
                status.putInt("tabs", body.optJSONArray("search_tabs") == null ? 0 : body.optJSONArray("search_tabs").length());
                String message = body.optString("message", body.optString("msg", ""));
                status.putBoolean("riskMessage", message.toLowerCase(java.util.Locale.ROOT).matches(".*(risk|shark|captcha|verify|blocked|风控|验证|频繁).*"));
                if (body.optInt("code", -1) == 0) successful++;
            } catch (Exception error) { status.putString("error", error.getClass().getSimpleName()); }
            getInstrumentation().sendStatus(2, status);
        }
        assertTrue("No search transport variant succeeded", successful > 0);
    }

    @SuppressWarnings("unchecked")
    public void testSearchParameterComparison() throws Exception {
        assertTrue(getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse(Account.load(getInstrumentation().getTargetContext()).loggedIn());
        Api api = new Api(getInstrumentation().getTargetContext());
        Method buildUrl = Api.class.getDeclaredMethod("url", String.class, Map.class);
        buildUrl.setAccessible(true);
        Method buildHeaders = Api.class.getDeclaredMethod("headers", boolean.class);
        buildHeaders.setAccessible(true);
        Field signing = Api.class.getDeclaredField("signerAdapter"); signing.setAccessible(true);
        int successful = 0;
        for (String variant : new String[]{"baseline", "without-device", "drama-tab", "without-device-drama", "without-device-drama-no-correction"}) {
            Map<String,String> query = new LinkedHashMap<>();
            query.put("query", "重生"); query.put("tab_name", "feed"); query.put("search_source", "1");
            query.put("offset", "0"); query.put("count", "0");
            query.put("use_correct", variant.endsWith("no-correction") ? "false" : "true");
            if (variant.contains("drama")) query.put("tab_type", "29");
            String url = (String) buildUrl.invoke(api, "/reading/bookapi/search/tab/v", query);
            if (variant.startsWith("without-device")) url = url.replaceAll("([?&])device_id=[^&]*&?", "$1").replace("?&", "?");
            Bundle status = new Bundle(); status.putString("variant", variant);
            try {
                Http.Response response = Http.get(url, (Map<String,String>) buildHeaders.invoke(api, false), (Http.Signer) signing.get(api));
                status.putInt("httpStatus", response.code);
                JSONObject body = new JSONObject(response.body);
                status.putInt("businessCode", body.optInt("code", -1));
                status.putInt("tabs", body.optJSONArray("search_tabs") == null ? 0 : body.optJSONArray("search_tabs").length());
                if (body.optInt("code", -1) == 0) successful++;
            } catch (Exception error) { status.putString("error", error.getClass().getSimpleName()); }
            getInstrumentation().sendStatus(2, status);
        }
        assertTrue("No search request variant succeeded", successful > 0);
    }
}
