package dev.lanhuo.anvilautotree.craft;

import dev.lanhuo.anvilautotree.AutoCraftConfig;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * 后台合成作业队列。
 *
 * <p>每个作业每 tick 的并行次数由 {@link #parallelismFor(ServerPlayer)} 决定，默认取配置
 * {@code parallel}（1024）。后续若要加入「提高并行度」的物品或机制，调用
 * {@link #setParallelismSource(ParallelismSource)} 即可接管该数值，无需改动作业执行逻辑。</p>
 */
public final class CraftJobManager {
    /** Hard upper bound for aggregate work even when many players queue at once. */
    private static final int MAX_SERVER_CRAFTS_PER_TICK = 8_192;
    /**
     * 并行度来源，参数为该作业所属玩家。
     */
    @FunctionalInterface
    public interface ParallelismSource {
        int parallelismFor(ServerPlayer player);
    }

    private static final List<CraftJob> JOBS = new ArrayList<>();
    private static ParallelismSource parallelismSource = player -> AutoCraftConfig.PARALLEL.get();
    private static int roundRobinCursor;

    private CraftJobManager() {
    }

    /**
     * 替换并行度来源，供后续扩展物品/机制使用。
     */
    public static void setParallelismSource(ParallelismSource source) {
        parallelismSource = source == null ? player -> AutoCraftConfig.PARALLEL.get() : source;
    }

    public static int parallelismFor(ServerPlayer player) {
        return Math.max(1, parallelismSource.parallelismFor(player));
    }

    public static void submit(CraftJob job) {
        JOBS.add(job);
    }

    public static void clear() {
        var pending = List.copyOf(JOBS);
        JOBS.clear();
        roundRobinCursor = 0;
        pending.forEach(CraftJobManager::recoverOutput);
    }

    static boolean busy(ServerPlayer player) {
        return JOBS.stream().anyMatch(job -> job.player() == player);
    }

    public static int size() {
        return JOBS.size();
    }

    public static int size(ServerPlayer player) {
        return (int) JOBS.stream().filter(job -> job.player() == player).count();
    }

    /** Cancels only this player's remaining steps and returns any held output. */
    public static int cancel(ServerPlayer player) {
        var cancelled = JOBS.stream().filter(job -> job.player() == player).toList();
        JOBS.removeAll(cancelled);
        for (var job : cancelled) {
            job.abort();
            complete(job);
        }
        return cancelled.size();
    }

    public static void tick(MinecraftServer server) {
        if (JOBS.isEmpty()) {
            return;
        }
        var completed = new ArrayList<CraftJob>();
        var scheduled = new ArrayList<>(JOBS);
        int start = Math.floorMod(roundRobinCursor, scheduled.size());
        int remaining = MAX_SERVER_CRAFTS_PER_TICK;
        for (int offset = 0; offset < scheduled.size() && remaining > 0; offset++) {
            CraftJob job = scheduled.get((start + offset) % scheduled.size());
            if (!JOBS.contains(job)) continue;
            if (job.player().isRemoved()) {
                // 玩家已离线：直接回收，避免对失效实体继续扣料/发包
                JOBS.remove(job);
                recoverOutput(job);
                continue;
            }
            try {
                int budget = Math.min(remaining, job.craftsPerTick(parallelismFor(job.player())));
                long used = job.tick(budget);
                remaining -= (int) Math.min(remaining, Math.max(0, used));
            } catch (RuntimeException exception) {
                // 单个作业出错不能把服务端 tick 带崩
                AnvilAutoTree.LOGGER.error("后台合成作业执行失败", exception);
                job.abort();
            }
            if (job.isFinished()) {
                JOBS.remove(job);
                completed.add(job);
            }
        }
        roundRobinCursor = JOBS.isEmpty() ? 0 : (start + 1) % JOBS.size();
        // Completion may call a delivery callback which submits another job.
        // Finish after the iterator closes so those jobs start on the next tick.
        completed.forEach(CraftJobManager::complete);
    }

    private static void complete(CraftJob job) {
        try {
            job.complete();
        } catch (RuntimeException exception) {
            AnvilAutoTree.LOGGER.error("Unable to complete crafting job", exception);
            recoverOutput(job);
        }
    }

    private static void recoverOutput(CraftJob job) {
        try {
            job.storePendingOutput();
        } catch (RuntimeException exception) {
            AnvilAutoTree.LOGGER.error("Unable to return pending crafting output", exception);
        }
    }
}
