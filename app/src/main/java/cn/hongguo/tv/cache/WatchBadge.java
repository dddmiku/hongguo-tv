package cn.hongguo.tv.cache;

/** One card's real viewing state, derived from local history without inventing data. */
public final class WatchBadge {
    public boolean watched;
    public int episode;
    public int totalEpisodes;
    public boolean finished;
    public int season = 1;
    public int watchedSeason;
    public boolean multiSeason;
}
