package cn.hongguo.tv.cache;

import android.test.InstrumentationTestCase;
import android.content.Context;
import org.json.JSONObject;
import cn.hongguo.tv.account.ProgressContract;
import cn.hongguo.tv.api.Api;

/** Real Android SQLite tests use a separate test database, never the viewer's library. */
public class HistoryStoreDeviceTest extends InstrumentationTestCase {
    private HistoryStore store;
    private Context context;
    @Override protected void setUp() throws Exception {super.setUp();context=getInstrumentation().getTargetContext();assertTrue(context.getPackageName().endsWith(".qa"));context.deleteDatabase("history-test.db");store=new HistoryStore(context,"history-test.db");}
    @Override protected void tearDown() throws Exception {store.close();context.deleteDatabase("history-test.db");super.tearDown();}
    private WatchRecord record(long id,int episode,long position,long at){WatchRecord r=new WatchRecord();r.seriesId=Long.toString(id);r.title="故事 "+id;r.episode=episode;r.position=position;r.watchedAt=at;r.vid="7699861398091746329";return r;}
    public void testCompletePagingAndAccountIsolation(){
        java.util.List<WatchRecord> rows=new java.util.ArrayList<>();for(int i=0;i<1500;i++)rows.add(record(7600000000000000000L+i,5,1234,1760000000000L+i));store.mergeAll("viewer-a",rows);
        assertEquals(1500,store.count("viewer-a"));assertEquals(0,store.count("viewer-b"));assertEquals(24,store.page("viewer-a","",0,24).size());assertEquals(12,store.page("viewer-a","",1488,24).size());assertEquals(1,store.count("viewer-a","7600000000000000200"));
    }
    public void testRecentReplayWinsInsteadOfMaximumEpisode(){WatchRecord newer=record(7600000000000000001L,2,850,1760000000002L),old=record(7600000000000000001L,80,54000,1760000000001L);store.merge("viewer",old,false);store.merge("viewer",newer,true);assertEquals(2,store.find("viewer",newer.seriesId).episode);assertEquals(850L,store.find("viewer",newer.seriesId).position);assertTrue(store.find("viewer",newer.seriesId).pending);}
    public void testOldAckCannotClearNewProgress(){WatchRecord first=record(7600000000000000002L,3,9000,1760000000001L);store.merge("viewer",first,true);WatchRecord second=first.copy();second.position=11000;second.watchedAt++;store.merge("viewer",second,true);store.acknowledge("viewer",first);assertEquals(1,store.pending("viewer").size());store.acknowledge("viewer",second);assertEquals(0,store.pending("viewer").size());}
    public void testRejectedHistoryAcknowledgementRemainsPendingAfterDatabaseReopen() throws Exception {
        WatchRecord sent=record(7600000000000000005L,4,12000,1760000000005L);
        store.merge("viewer",sent,true);
        JSONObject[] rejected={
            new JSONObject().put("code",0).put("data",new JSONObject().put("update_fail_datas",
                new org.json.JSONArray().put(new JSONObject().put("book_id_str",sent.seriesId)))),
            new JSONObject().put("code",0).put("error_code",403).put("message","success"),
            new JSONObject().put("code",0).put("data",new JSONObject().put("update_fail_datas","invalid"))
        };
        for(JSONObject response:rejected){
            if(ProgressContract.historyUpdateAccepted(response))store.acknowledge("viewer",sent);
            assertEquals("Rejected updates must retain the retry marker",1,store.pending("viewer").size());
        }
        store.close();store=new HistoryStore(context,"history-test.db");
        assertEquals(1,store.pending("viewer").size());
        WatchRecord kept=store.find("viewer",sent.seriesId);
        assertEquals(sent.position,kept.position);assertEquals(sent.watchedAt,kept.watchedAt);
        assertEquals(sent.episode,kept.episode);assertEquals(sent.vid,kept.vid);
        JSONObject accepted=new JSONObject().put("code",0).put("data",
            new JSONObject().put("update_fail_datas",new org.json.JSONArray()));
        assertTrue(ProgressContract.historyUpdateAccepted(accepted));
        store.acknowledge("viewer",sent);assertEquals(0,store.pending("viewer").size());
    }
    public void testAcknowledgementCannotClearAnotherOwnersPendingRecord(){
        WatchRecord sent=record(7600000000000000006L,3,9000,1760000000006L);
        store.merge("viewer-a",sent,true);store.merge("viewer-b",sent,true);
        store.acknowledge("viewer-b",sent);
        assertEquals(1,store.pending("viewer-a").size());assertEquals(0,store.pending("viewer-b").size());
        assertNotNull(store.find("viewer-a",sent.seriesId));assertNotNull(store.find("viewer-b",sent.seriesId));
    }
    public void testCloudTimeConflictAndMetadataPreservation(){WatchRecord local=record(7600000000000000003L,10,15000,1760000000003L);local.duration=179420;store.merge("viewer",local,true);WatchRecord remote=local.copy();remote.watchedAt--;remote.position=900;remote.title="";remote.cover="";remote.duration=0;store.merge("viewer",remote,false);assertEquals(15000L,store.find("viewer",local.seriesId).position);assertEquals(179420L,store.find("viewer",local.seriesId).duration);remote.watchedAt=local.watchedAt+1;remote.episode=1;remote.vid="7699861290088401945";store.merge("viewer",remote,false);assertEquals(1,store.find("viewer",local.seriesId).episode);assertEquals(0L,store.find("viewer",local.seriesId).duration);assertEquals(0,store.pending("viewer").size());}
    public void testRemovedEntryDoesNotReappearOnCloudRefresh(){WatchRecord r=record(7600000000000000004L,1,2000,1);store.merge("viewer",r,false);store.remove("viewer",r.seriesId);store.merge("viewer",r,false);assertEquals(0,store.count("viewer"));r.watchedAt=System.currentTimeMillis()+1;store.merge("viewer",r,true);assertEquals(1,store.count("viewer"));}
    public void testOfficialTwoStoreContractUsesOneRealTimestamp() throws Exception {WatchRecord r=record(7699859403758914622L,20,45035,1794000000000L);r.duration=179420;JSONObject history=ProgressContract.historyBody(r).getJSONArray("update_datas").getJSONObject(0),resume=ProgressContract.resumeBody(r).getJSONArray("books").getJSONObject(0);assertEquals(r.watchedAt,history.getLong("read_timestamp_ms"));assertEquals(r.watchedAt,resume.getLong("read_timestamp_ms"));assertEquals(45035L,resume.getLong("current_play_time"));assertEquals(r.vid,resume.getString("item_id"));assertEquals(r.seriesId,resume.getString("book_id"));assertEquals(20,resume.getInt("vid_index"));}
    public void testWatchBadgesCoverFinishedProgressAndFamilySeasons(){
        WatchRecord first=record(7600000000000000101L,30,100000,1760000000001L);first.title="星光第一季";first.total=30;first.duration=100000;
        WatchRecord second=record(7600000000000000102L,5,10000,1760000000002L);second.title="星光第二季";second.total=80;second.duration=100000;
        store.merge("badge-viewer",first,false);store.merge("badge-viewer",second,false);
        Api.Series a=new Api.Series();a.seriesId=first.seriesId;a.title="星光第一季";a.episodeCount=30;
        Api.Series b=new Api.Series();b.seriesId=second.seriesId;b.title="星光第二季";b.episodeCount=80;
        Api.Series c=new Api.Series();c.seriesId="7600000000000000103";c.title="星光第三季";c.episodeCount=90;
        java.util.Map<String,WatchBadge> badges=store.watchBadges("badge-viewer",java.util.Arrays.asList(a,b,c));
        assertTrue(badges.get(a.seriesId).watched);assertTrue(badges.get(a.seriesId).finished);assertTrue(badges.get(a.seriesId).multiSeason);assertEquals(2,badges.get(a.seriesId).watchedSeason);
        assertTrue(badges.get(b.seriesId).watched);assertFalse(badges.get(b.seriesId).finished);assertEquals(5,badges.get(b.seriesId).episode);assertEquals(80,badges.get(b.seriesId).totalEpisodes);assertEquals("看到第2季",WatchBadges.seasonText(badges.get(b.seriesId)));assertEquals("第5集/共80集",WatchBadges.progressText(badges.get(b.seriesId)));
        assertFalse(badges.get(c.seriesId).watched);assertTrue(badges.get(c.seriesId).multiSeason);assertEquals("看到第2季",WatchBadges.seasonText(badges.get(c.seriesId)));assertEquals("看到第2季",WatchBadges.summary(badges.get(c.seriesId)));
    }
}
