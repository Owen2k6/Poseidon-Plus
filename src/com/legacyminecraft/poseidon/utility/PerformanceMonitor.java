package com.legacyminecraft.poseidon.utility;

import com.legacyminecraft.poseidon.PoseidonConfig;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Holds the listener and synchronous task execution statistics for this session.
 * <p>
 * Ported from Project Poseidon, where these maps live on PoseidonServer. Poseidon Plus has no PoseidonServer,
 * so they are kept here instead.
 */
public final class PerformanceMonitor {
    private static final Map<String, PerformanceStatistic> listenerPerformance = new ConcurrentHashMap<String, PerformanceStatistic>();
    private static final Map<String, PerformanceStatistic> taskPerformance = new ConcurrentHashMap<String, PerformanceStatistic>();

    private PerformanceMonitor() {
    }

    /**
     * @return listener statistics, keyed by "PluginName:listener.class.Name:EVENT_TYPE"
     */
    public static Map<String, PerformanceStatistic> getListenerPerformance() {
        return listenerPerformance;
    }

    /**
     * @return synchronous task statistics, keyed by plugin name
     */
    public static Map<String, PerformanceStatistic> getTaskPerformance() {
        return taskPerformance;
    }

    // Generic method to sort any performance map, slowest average first
    public static Map<String, PerformanceStatistic> getSortedPerformance(Map<String, PerformanceStatistic> unsortedMap) {
        return unsortedMap.entrySet()
                .stream()
                .sorted(Map.Entry.<String, PerformanceStatistic>comparingByValue(
                        Comparator.comparingLong(PerformanceStatistic::getAverageExecutionTime)
                                .thenComparingLong(PerformanceStatistic::getTotalExecutionTime)
                                .reversed()
                ))
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        Map.Entry::getValue,
                        (e1, e2) -> e1, // if same key, keep the first
                        LinkedHashMap::new
                ));
    }

    public static Map<String, PerformanceStatistic> getSortedListenerPerformance() {
        return getSortedPerformance(listenerPerformance);
    }

    public static Map<String, PerformanceStatistic> getSortedTaskPerformance() {
        return getSortedPerformance(taskPerformance);
    }

    /**
     * Logs the statistics collected this session, if enabled in poseidon.yml. Called on server shutdown.
     */
    public static void printShutdownStatistics(Logger log) {
        PoseidonConfig config = PoseidonConfig.getInstance();

        if (config.getConfigBoolean("settings.performance-monitoring.listener-reporting.print-statistics-on-shutdown.enabled")) {
            printStatistics(log, "Listener", "Listener statistics from this session:", getSortedListenerPerformance());
        }

        if (config.getConfigBoolean("settings.performance-monitoring.task-reporting.print-statistics-on-shutdown.enabled")) {
            printStatistics(log, "Task", "Synchronous task statistics from this session:", getSortedTaskPerformance());
        }
    }

    private static void printStatistics(Logger log, String type, String header, Map<String, PerformanceStatistic> statistics) {
        if (statistics.isEmpty()) {
            return;
        }

        log.info("[Poseidon] " + header);

        for (Map.Entry<String, PerformanceStatistic> entry : statistics.entrySet()) {
            PerformanceStatistic stats = entry.getValue();

            // Skip anything that never took a measurable amount of time
            if (stats.getMaxExecutionTime() == 0) {
                continue;
            }

            log.info(String.format("[Poseidon] %s: %s - Processed %d events, Total Execution Time: %d ms, Avg Time: %d ms, Max Time: %d ms",
                    type,
                    entry.getKey(),
                    stats.getEventCount(),
                    stats.getTotalExecutionTime(),
                    stats.getAverageExecutionTime(),
                    stats.getMaxExecutionTime()));
        }
    }
}
