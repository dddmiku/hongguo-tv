package cn.hongguo.tv.ui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import cn.hongguo.tv.account.Account;
import cn.hongguo.tv.api.Api;
import cn.hongguo.tv.cache.HistoryStore;
import cn.hongguo.tv.cache.PlayProgress;
import cn.hongguo.tv.cache.WatchRecord;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Real search worker, views and DPAD routing, with offline public fixture data only. */
public final class SearchGridDeviceTest extends InstrumentationTestCase {
    private SearchFixtureActivity search;
    private WatchRecord previousProgress;
    private String progressOwner;
    private boolean wroteProgress;
    private boolean detailOpen;

    @Override protected void setUp() throws Exception {
        super.setUp();
        assertTrue("Only the isolated QA app may execute this fixture",
                getInstrumentation().getTargetContext().getPackageName().endsWith(".qa"));
        assertFalse("An existing account must never be replaced by the grid fixture",
                Account.load(getInstrumentation().getTargetContext()).loggedIn());
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (detailOpen) getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            if (search != null && !main(search::isDestroyed)) {
                main(() -> { search.finish(); return null; });
                waitFor("Grid fixture activity did not close", search::isDestroyed);
            }
            if (wroteProgress) {
                HistoryStore store = HistoryStore.get(getInstrumentation().getTargetContext());
                if (previousProgress == null) store.remove(progressOwner, SearchFixtureActivity.gridId(0));
                else store.merge(progressOwner, previousProgress, false);
            }
        } finally { super.tearDown(); }
    }

    private <T> T main(Supplier<T> action) {
        FutureTask<T> task = new FutureTask<>(action::get);
        getInstrumentation().runOnMainSync(task);
        try { return task.get(); }
        catch (Exception error) { throw new AssertionError("Grid UI operation failed", error); }
    }

    private Object field(String name) {
        try { Field value = SearchActivity.class.getDeclaredField(name); value.setAccessible(true); return value.get(search); }
        catch (ReflectiveOperationException error) { throw new AssertionError("Grid observation field unavailable", error); }
    }

    private ViewGroup results() { return (ViewGroup) field("results"); }
    private ScrollView scroll() { return (ScrollView) field("resultsScroll"); }
    private EditText input() { return (EditText) field("input"); }
    private View go() { return (View) field("go"); }
    private int dp(int value) { return TvUi.dp(search, value); }

    private void open() {
        search = (SearchFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), SearchFixtureActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitFor("Search fixture window did not become active", search::hasWindowFocus);
        submit(SearchFixtureActivity.GRID_QUERY);
        waitFor("Twenty fixture results did not render", () -> main(() -> results().getChildCount() == SearchFixtureActivity.GRID_COUNT
                && "找到 20 部".contentEquals(((TextView) field("status")).getText())
                && results().getChildAt(0).getWidth() > 0 && results().getChildAt(0).getHeight() > 0));
    }

    private void submit(String query) {
        assertTrue("Search submit did not reach the original callback", main(() -> {
            input().setText(query); return go().performClick();
        }));
    }

    public void testDenseGridUsesThreeColumnsAndKeepsReadableMetadata() {
        open();
        Bundle geometry = main(() -> {
            Bundle output = new Bundle();
            output.putString("searchGridProbe", "viewport-v1");
            output.putInt("resultCount", results().getChildCount());
            output.putInt("viewportWidth", scroll().getWidth());
            output.putInt("viewportHeight", scroll().getHeight());
            output.putInt("firstCardWidth", results().getChildAt(0).getWidth());
            output.putInt("firstCardHeight", results().getChildAt(0).getHeight());
            output.putInt("fullyVisibleCards", fullyVisibleCount());
            return output;
        });
        getInstrumentation().sendStatus(2, geometry);
        assertTrue("Search still renders one full-width result per line", main(() -> {
            View first = results().getChildAt(0), second = results().getChildAt(1), third = results().getChildAt(2);
            return results() instanceof GridLayout && first.getTop() == second.getTop() && second.getTop() == third.getTop()
                    && first.getRight() <= second.getLeft() && second.getRight() <= third.getLeft();
        }));
        assertTrue("Fourth result must begin the next row", main(() -> results().getChildAt(3).getTop() > results().getChildAt(0).getTop()
                && results().getChildAt(3).getLeft() == results().getChildAt(0).getLeft()));
        assertTrue("The first screen did not use the available space for at least nine works", main(() -> fullyVisibleCount() >= 9));
        assertTrue("Long title or episode metadata was vertically clipped", main(() -> {
            View card = results().getChildAt(0);
            TextView title = findText(card, SearchFixtureActivity.GRID_LONG_TITLE);
            TextView total = findTextContaining(card, "30 集");
            return title != null && title.getMaxLines() == 2 && title.getLayout() != null
                    && title.getLayout().getLineCount() >= 2 && total != null && textFits(card);
        }));
        assertEquals("A grid redraw must not request search again", 1, search.totalRequests.get());
        captureGridIfRequested();
    }

    /** Explicit capture only: fixed public fixture views, never a normal test or user account. */
    private void captureGridIfRequested() {
        Bundle arguments = ((android.test.InstrumentationTestRunner) getInstrumentation()).getArguments();
        if (!"true".equals(arguments.getString("capture_search_grid"))) return;
        assertTrue("Only the active controlled fixture may be captured", main(() ->
                search.hasWindowFocus() && !search.isFinishing() && !search.isDestroyed()
                        && results().getChildCount() == SearchFixtureActivity.GRID_COUNT
                        && SearchFixtureActivity.GRID_QUERY.contentEquals(input().getText())
                        && !Account.load(search).loggedIn()));
        assertTrue("Window capture requires Android 26 or later", android.os.Build.VERSION.SDK_INT >= 26);
        try { Thread.sleep(200); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError("Search draw wait interrupted", error); }
        int[] first = captureWindowGeometry();
        try { Thread.sleep(100); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError("Search viewport wait interrupted", error); }
        int[] second = captureWindowGeometry();
        assertTrue("Search window and result viewport must be stable before capture",
                first[0] > 0 && first[1] > 0 && first[2] > 0 && first[3] > 0 && Arrays.equals(first, second));
        File directory = search.getExternalFilesDir(null);
        assertNotNull("QA screenshot directory is unavailable", directory);
        File target = new File(directory, "search-grid.png");
        Bitmap screenshot = Bitmap.createBitmap(second[0], second[1], Bitmap.Config.ARGB_8888);
        CountDownLatch copied = new CountDownLatch(1);
        AtomicInteger copyResult = new AtomicInteger(-1);
        try {
            main(() -> {
                assertTrue("Search window changed before copying", search.hasWindowFocus() && search.getWindow().getDecorView().isAttachedToWindow());
                // Copy this Activity's actual surface, not UiAutomation's
                // asynchronously selected whole-device/launcher window.
                PixelCopy.request(search.getWindow(), screenshot, result -> {
                    copyResult.set(result); copied.countDown();
                }, new Handler(Looper.getMainLooper()));
                return null;
            });
            assertTrue("Search window screenshot timed out", copied.await(5, TimeUnit.SECONDS));
            assertEquals("Search window screenshot failed", PixelCopy.SUCCESS, copyResult.get());
            assertEquals("QA screenshot must stay in the application-specific directory",
                    directory.getCanonicalFile(), target.getCanonicalFile().getParentFile());
            try (FileOutputStream output = new FileOutputStream(target)) {
                assertTrue("QA screenshot encoding failed", screenshot.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            assertTrue("The QA screenshot file is empty", target.isFile() && target.length() > 0);
        } catch (IOException error) {
            throw new AssertionError("Controlled QA screenshot could not be written", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Search window copy interrupted", error);
        } finally { screenshot.recycle(); }
    }

    private int[] captureWindowGeometry() {
        return main(() -> {
            View decor = search.getWindow().getDecorView(), firstCard = results().getChildAt(0);
            assertTrue("Only the live search window may provide capture geometry", search.hasWindowFocus()
                    && decor.isAttachedToWindow() && results().getChildCount() == SearchFixtureActivity.GRID_COUNT);
            return new int[]{decor.getWidth(), decor.getHeight(), scroll().getWidth(), scroll().getHeight(),
                    firstCard.getWidth(), firstCard.getHeight(), scroll().getScrollY()};
        });
    }

    public void testRemoteMovesWithinRowsAndClampsTheIncompleteLastRow() {
        open();
        assertTrue(main(() -> results().getChildAt(0).requestFocus()));
        key(KeyEvent.KEYCODE_DPAD_LEFT, 0);
        key(KeyEvent.KEYCODE_DPAD_RIGHT, 1);
        key(KeyEvent.KEYCODE_DPAD_RIGHT, 2);
        key(KeyEvent.KEYCODE_DPAD_RIGHT, 2);
        key(KeyEvent.KEYCODE_DPAD_DOWN, 5);
        key(KeyEvent.KEYCODE_DPAD_UP, 2);
        key(KeyEvent.KEYCODE_DPAD_UP, -1);
        key(KeyEvent.KEYCODE_DPAD_DOWN, 0);
        assertTrue(main(() -> results().getChildAt(17).requestFocus()));
        key(KeyEvent.KEYCODE_DPAD_DOWN, 19);
        key(KeyEvent.KEYCODE_DPAD_DOWN, 19);
        key(KeyEvent.KEYCODE_DPAD_LEFT, 18);
        key(KeyEvent.KEYCODE_DPAD_LEFT, 18);
        key(KeyEvent.KEYCODE_DPAD_RIGHT, 19);
        key(KeyEvent.KEYCODE_DPAD_RIGHT, 19);
        key(KeyEvent.KEYCODE_DPAD_UP, 16);
        assertEquals("Remote traversal unexpectedly reloaded the search", 1, search.totalRequests.get());
    }

    public void testNarrowViewportReflowsTheSameCardsWithoutStealingFocus() {
        open();
        View[] cards = main(() -> snapshotCards());
        assertTrue(main(() -> cards[11].requestFocus()));
        resizeWidth(dp(600));
        waitFor("Narrow viewport did not become two columns", () -> main(() ->
                results().getChildAt(0).getTop() == results().getChildAt(1).getTop()
                        && results().getChildAt(2).getTop() > results().getChildAt(0).getTop()));
        assertTrue("Relayout replaced the results or lost the selected work", main(() -> sameCards(cards) && search.getCurrentFocus() == cards[11]));
        resizeWidth(dp(280));
        waitFor("Small viewport did not become one readable column", () -> main(() ->
                results().getChildAt(1).getTop() > results().getChildAt(0).getTop()));
        assertTrue(main(() -> sameCards(cards) && textFits(cards[0]) && search.getCurrentFocus() == cards[11]));
        resizeWidth(ViewGroup.LayoutParams.MATCH_PARENT);
        waitFor("Restored viewport did not restore three columns", () -> main(() ->
                results().getChildAt(0).getTop() == results().getChildAt(2).getTop()));
        assertTrue(main(() -> sameCards(cards) && search.getCurrentFocus() == cards[11]));
        assertEquals(1, search.totalRequests.get());
    }

    public void testShortViewportKeepsInputFocusAndDoesNotClipText() {
        open();
        View[] cards = main(this::snapshotCards);
        assertTrue(main(() -> input().requestFocus()));
        main(() -> {
            LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) scroll().getLayoutParams();
            params.height = dp(180); params.weight = 0; scroll().setLayoutParams(params); return null;
        });
        waitFor("Viewport resize did not settle", () -> main(() -> scroll().getHeight() == dp(180)));
        assertTrue("IME-like viewport change stole input focus", main(() -> search.getCurrentFocus() == input()));
        assertTrue("Viewport resize replaced or clipped result data", main(() -> sameCards(cards) && textFits(cards[0])));
        assertEquals(1, search.totalRequests.get());
    }

    public void testLongTitleAndSavedProgressRemainReadableInTheGrid() {
        search = (SearchFixtureActivity) getInstrumentation().startActivitySync(
                new Intent(getInstrumentation().getTargetContext(), SearchFixtureActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitFor("Search fixture did not become active", search::hasWindowFocus);
        progressOwner = Account.load(search).libraryKey();
        previousProgress = HistoryStore.get(search).find(progressOwner, SearchFixtureActivity.gridId(0));
        new PlayProgress(search).save(SearchFixtureActivity.gridId(0), 7, 1200);
        wroteProgress = true;
        submit(SearchFixtureActivity.GRID_QUERY);
        waitFor("Grid with saved progress did not render", () -> main(() -> results().getChildCount() == SearchFixtureActivity.GRID_COUNT
                && findTextContaining(results().getChildAt(0), "第7集/共30集") != null));
        assertTrue("Saved progress or long title was clipped", main(() -> textFits(results().getChildAt(0))));
        assertEquals(1, search.totalRequests.get());
    }

    public void testGridOrderAndOriginalSelectionCallbackSurviveOpeningDetail() {
        open();
        View[] cards = main(this::snapshotCards);
        for (int index = 0; index < cards.length; index++) {
            final int selected = index;
            assertTrue("Grid reordered or rebound a work to another click callback", main(() -> {
                Api.Series series = selectedObject(cards[selected]);
                return SearchFixtureActivity.gridId(selected).equals(series.seriesId)
                        && SearchFixtureActivity.gridTitle(selected).equals(series.title)
                        && series.title.contentEquals(cards[selected].getContentDescription()) && cards[selected].hasOnClickListeners();
            }));
        }
        assertTrue(main(() -> cards[1].requestFocus()));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
        detailOpen = true;
        waitFor("Original search click did not open the selected detail sheet", () -> {
            List<String> texts = activeTexts();
            return texts.contains("故事详情") && texts.contains(SearchFixtureActivity.gridTitle(1));
        });
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        detailOpen = false;
        waitFor("Closing detail did not return to the search window", search::hasWindowFocus);
        assertTrue("Closing detail replaced loaded search cards", main(() -> sameCards(cards)));
        assertEquals(1, search.totalRequests.get());
    }

    private void resizeWidth(int width) {
        main(() -> { LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) scroll().getLayoutParams();
            params.width = width; scroll().setLayoutParams(params); return null; });
    }

    private View[] snapshotCards() {
        View[] snapshot = new View[results().getChildCount()];
        for (int index = 0; index < snapshot.length; index++) snapshot[index] = results().getChildAt(index);
        return snapshot;
    }

    private boolean sameCards(View[] before) {
        if (results().getChildCount() != before.length) return false;
        for (int index = 0; index < before.length; index++) if (before[index] != results().getChildAt(index)) return false;
        return true;
    }

    private void key(int code, int resultIndex) {
        getInstrumentation().sendKeyDownUpSync(code);
        waitFor("Remote key did not reach the expected row/column", () -> main(() ->
                search.getCurrentFocus() == (resultIndex < 0 ? go() : results().getChildAt(resultIndex))));
    }

    private int fullyVisibleCount() {
        int visible = 0;
        for (int index = 0; index < results().getChildCount(); index++) {
            View card = results().getChildAt(index); Rect rect = new Rect();
            if (card.getGlobalVisibleRect(rect) && rect.width() == card.getWidth() && rect.height() == card.getHeight()) visible++;
        }
        return visible;
    }

    private boolean textFits(View view) {
        if (view instanceof TextView) {
            TextView text = (TextView) view;
            if (text.getLayout() == null || text.getLayout().getLineCount() == 0) return false;
            int lines = Math.min(text.getMaxLines(), text.getLayout().getLineCount());
            return text.getLayout().getLineBottom(lines - 1)
                    <= text.getHeight() - text.getCompoundPaddingTop() - text.getCompoundPaddingBottom();
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) if (!textFits(group.getChildAt(index))) return false;
        }
        return true;
    }

    private TextView findText(View root, String value) {
        if (root instanceof TextView && value.contentEquals(((TextView) root).getText())) return (TextView) root;
        if (root instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) root).getChildCount(); index++) {
            TextView found = findText(((ViewGroup) root).getChildAt(index), value); if (found != null) return found;
        }
        return null;
    }

    private TextView findTextContaining(View root, String value) {
        if (root instanceof TextView && ((TextView) root).getText().toString().contains(value)) return (TextView) root;
        if (root instanceof ViewGroup) for (int index = 0; index < ((ViewGroup) root).getChildCount(); index++) {
            TextView found = findTextContaining(((ViewGroup) root).getChildAt(index), value); if (found != null) return found;
        }
        return null;
    }

    private Api.Series selectedObject(View row) {
        if (row.getTag() instanceof Api.Series) return (Api.Series) row.getTag();
        try {
            Field infoField = View.class.getDeclaredField("mListenerInfo"); infoField.setAccessible(true);
            Object info = infoField.get(row);
            Field clickField = info.getClass().getDeclaredField("mOnClickListener"); clickField.setAccessible(true);
            Object click = clickField.get(info); Api.Series selected = null;
            for (Field captured : click.getClass().getDeclaredFields()) {
                if (!Api.Series.class.isAssignableFrom(captured.getType())) continue;
                captured.setAccessible(true); Object value = captured.get(click);
                if (value instanceof Api.Series) {
                    if (selected != null && selected != value) throw new AssertionError("Ambiguous card callback");
                    selected = (Api.Series) value;
                }
            }
            if (selected == null) throw new AssertionError("No series bound to card callback"); return selected;
        } catch (ReflectiveOperationException error) { throw new AssertionError("Card selection observation failed", error); }
    }

    private List<String> activeTexts() {
        List<String> texts = new ArrayList<>();
        AccessibilityNodeInfo root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
        if (root != null) try {
            if (getInstrumentation().getTargetContext().getPackageName().contentEquals(root.getPackageName())) collectTexts(root, texts);
        } finally { root.recycle(); }
        return texts;
    }

    private void collectTexts(AccessibilityNodeInfo node, List<String> texts) {
        if (node.getText() != null) texts.add(node.getText().toString());
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo child = node.getChild(index);
            if (child != null) try { collectTexts(child, texts); } finally { child.recycle(); }
        }
    }

    private void waitFor(String message, Supplier<Boolean> condition) {
        long deadline = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) return;
            try { Thread.sleep(25); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
        }
        fail(message);
    }
}
