package com.legacyminecraft.poseidon.utility;

/**
 * Execution time statistics (in milliseconds) for a single listener or plugin task source.
 * Ported from Project Poseidon.
 */
public class PerformanceStatistic {
    private long minTime = Long.MAX_VALUE;
    private long maxTime = 0;
    private long totalTime = 0;
    private long count = 0;

    // Update the stats with a new execution time
    public synchronized void update(long duration) {
        if (duration < minTime) {
            minTime = duration;
        }
        if (duration > maxTime) {
            maxTime = duration;
        }
        totalTime += duration;
        count++;
    }

    // Retrieve the average execution time
    synchronized long getAverageTime() {
        return count > 0 ? totalTime / count : 0;
    }

    // Print the statistics for this listener
    public synchronized String printStats() {
        return String.format("Called: %d times, Min: %dms, Avg: %dms, Max: %dms", count, getMinExecutionTime(), getAverageTime(), maxTime);
    }

    public synchronized long getEventCount() {
        return count;
    }

    public synchronized long getTotalExecutionTime() {
        return totalTime;
    }

    public long getAverageExecutionTime() {
        return getAverageTime();
    }

    public synchronized long getMinExecutionTime() {
        return count > 0 ? minTime : 0;
    }

    public synchronized long getMaxExecutionTime() {
        return maxTime;
    }
}
