package org.bukkit.craftbukkit.scheduler;

import com.legacyminecraft.poseidon.PoseidonConfig;
import com.legacyminecraft.poseidon.utility.PerformanceMonitor;
import com.legacyminecraft.poseidon.utility.PerformanceStatistic;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scheduler.BukkitWorker;

import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.logging.Logger;

public class CraftScheduler implements BukkitScheduler, Runnable {

    private static final Logger logger = Logger.getLogger("Minecraft");

    private final CraftServer server;

    private final CraftThreadManager craftThreadManager = new CraftThreadManager();

    private final LinkedList<CraftTask> mainThreadQueue = new LinkedList<CraftTask>();
    private final LinkedList<CraftTask> syncedTasks = new LinkedList<CraftTask>();

    private final TreeMap<CraftTask, Boolean> schedulerQueue = new TreeMap<CraftTask, Boolean>();

    private final Object currentTickSync = new Object();
    private Long currentTick = 0L;

    // This lock locks the mainThreadQueue and the currentTick value
    private final Lock mainThreadLock = new ReentrantLock();
    private final Lock syncedTasksLock = new ReentrantLock();

    public void run() {

        while (true) {
            boolean stop = false;
            long firstTick = -1;
            long currentTick = -1;
            CraftTask first = null;
            do {
                synchronized (schedulerQueue) {
                    first = null;
                    if (!schedulerQueue.isEmpty()) {
                        first = schedulerQueue.firstKey();
                        if (first != null) {
                            currentTick = getCurrentTick();

                            firstTick = first.getExecutionTick();

                            if (currentTick >= firstTick) {
                                schedulerQueue.remove(first);
                                processTask(first);
                                if (first.getPeriod() >= 0) {
                                    first.updateExecution();
                                    schedulerQueue.put(first, first.isSync());
                                }
                            } else {
                                stop = true;
                            }
                        } else {
                            stop = true;
                        }
                    } else {
                        stop = true;
                    }
                }
            } while (!stop);

            long sleepTime = 0;
            if (first == null) {
                sleepTime = 60000L;
            } else {
                currentTick = getCurrentTick();
                sleepTime = (firstTick - currentTick) * 50 + 25;
            }

            if (sleepTime < 50L) {
                sleepTime = 50L;
            } else if (sleepTime > 60000L) {
                sleepTime = 60000L;
            }

            synchronized (schedulerQueue) {
                try {
                    schedulerQueue.wait(sleepTime);
                } catch (InterruptedException ignored) {}
            }
        }
    }

    void processTask(CraftTask task) {
        if (task.isSync()) {
            addToMainThreadQueue(task);
        } else {
            craftThreadManager.executeTask(task.getTask(), task.getOwner(), task.getIdNumber());
        }
    }

    public CraftScheduler(CraftServer server) {
        this.server = server;

        Thread t = new Thread(this);
        t.start();

        // Project Poseidon - Start - Synchronous task performance reporting
        PoseidonConfig config = PoseidonConfig.getInstance();
        this.taskPerformanceEnabled = config.getConfigBoolean("settings.performance-monitoring.task-reporting.enabled");
        this.printOnSlowTask = config.getConfigBoolean("settings.performance-monitoring.task-reporting.print-on-slow-tasks.enabled");
        this.printOnSlowTaskThreshold = config.getConfigInteger("settings.performance-monitoring.task-reporting.print-on-slow-tasks.value");

        this.taskPerformance = PerformanceMonitor.getTaskPerformance();
        // Project Poseidon - End - Synchronous task performance reporting
    }

    // Project Poseidon - Start - Synchronous task performance reporting
    private final boolean taskPerformanceEnabled;
    private final Map<String, PerformanceStatistic> taskPerformance;

    private final boolean printOnSlowTask;
    private final int printOnSlowTaskThreshold;

    /**
     * Records how long a synchronous task took to run, and warns in the console if it was slow.
     */
    private void recordTaskPerformance(CraftTask task, long startTime) {
        if (!taskPerformanceEnabled) {
            return;
        }

        long duration = System.currentTimeMillis() - startTime;

        String taskKey = (task.getOwner() == null || task.getOwner().getDescription() == null || task.getOwner().getDescription().getName() == null)
                ? "Unknown"
                : task.getOwner().getDescription().getName();

        PerformanceStatistic statistic = taskPerformance.computeIfAbsent(taskKey, k -> new PerformanceStatistic());
        statistic.update(duration);

        // If task took longer than the threshold, print the performance statistics for the plugin
        if (printOnSlowTask && duration > printOnSlowTaskThreshold) {
            logger.log(Level.WARNING, String.format(
                    "[Poseidon] Synchronous task %s from plugin %s took %d milliseconds. Statistics: %s",
                    task.getTask().getClass().getName(),
                    taskKey,
                    duration,
                    statistic.printStats()
            ));
        }
    }
    // Project Poseidon - End - Synchronous task performance reporting

    // If the main thread cannot obtain the lock, it doesn't wait
    public void mainThreadHeartbeat(long currentTick) {
        if (syncedTasksLock.tryLock()) {
            try {
                if (mainThreadLock.tryLock()) {
                    try {
                        this.currentTick = currentTick;
                        while (!mainThreadQueue.isEmpty()) {
                            syncedTasks.addLast(mainThreadQueue.removeFirst());
                        }
                    } finally {
                        mainThreadLock.unlock();
                    }
                }
                long breakTime = System.currentTimeMillis() + 35; // max time spent in loop = 35ms
                while (!syncedTasks.isEmpty() && System.currentTimeMillis() <= breakTime) {
                    CraftTask task = syncedTasks.removeFirst();
                    long startTime = System.currentTimeMillis(); // Project Poseidon - Synchronous task performance reporting
                    try {
                        task.getTask().run();
                    } catch (Throwable t) {
                        // Bad plugin!
                        logger.log(Level.WARNING, "Task of '" + task.getOwner().getDescription().getName() + "' generated an exception", t);
                        synchronized (schedulerQueue) {
                            schedulerQueue.remove(task);
                        }
                    }
                    recordTaskPerformance(task, startTime); // Project Poseidon - Synchronous task performance reporting
                }
            } finally {
                syncedTasksLock.unlock();
            }
        }
    }

    long getCurrentTick() {
        mainThreadLock.lock();
        long tempTick = 0;
        try {
            tempTick = currentTick;
        } finally {
            mainThreadLock.unlock();
        }
        return tempTick;
    }

    void addToMainThreadQueue(CraftTask task) {
        mainThreadLock.lock();
        try {
            mainThreadQueue.addLast(task);
        } finally {
            mainThreadLock.unlock();
        }
    }

    void wipeSyncedTasks() {
        syncedTasksLock.lock();
        try {
            syncedTasks.clear();
        } finally {
            syncedTasksLock.unlock();
        }
    }

    void wipeMainThreadQueue() {
        mainThreadLock.lock();
        try {
            mainThreadQueue.clear();
        } finally {
            mainThreadLock.unlock();
        }
    }

    public int scheduleSyncDelayedTask(Plugin plugin, Runnable task, long delay) {
        return scheduleSyncRepeatingTask(plugin, task, delay, -1);
    }

    public int scheduleSyncDelayedTask(Plugin plugin, Runnable task) {
        return scheduleSyncDelayedTask(plugin, task, 0L);
    }

    public int scheduleSyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        if (task == null) {
            throw new IllegalArgumentException("Task cannot be null");
        }
        if (delay < 0) {
            throw new IllegalArgumentException("Delay cannot be less than 0");
        }

        CraftTask newTask = new CraftTask(plugin, task, true, getCurrentTick() + delay, period);

        synchronized (schedulerQueue) {
            schedulerQueue.put(newTask, true);
            schedulerQueue.notify();
        }
        return newTask.getIdNumber();
    }

    public int scheduleAsyncDelayedTask(Plugin plugin, Runnable task, long delay) {
        return scheduleAsyncRepeatingTask(plugin, task, delay, -1);
    }

    public int scheduleAsyncDelayedTask(Plugin plugin, Runnable task) {
        return scheduleAsyncDelayedTask(plugin, task, 0L);
    }

    public int scheduleAsyncRepeatingTask(Plugin plugin, Runnable task, long delay, long period) {
        if (plugin == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        if (task == null) {
            throw new IllegalArgumentException("Task cannot be null");
        }
        if (delay < 0) {
            throw new IllegalArgumentException("Delay cannot be less than 0");
        }

        CraftTask newTask = new CraftTask(plugin, task, false, getCurrentTick() + delay, period);

        synchronized (schedulerQueue) {
            schedulerQueue.put(newTask, false);
            schedulerQueue.notify();
        }
        return newTask.getIdNumber();
    }

    public <T> Future<T> callSyncMethod(Plugin plugin, Callable<T> task) {
        CraftFuture<T> craftFuture = new CraftFuture<T>(this, task);
        synchronized (craftFuture) {
            int taskId = scheduleSyncDelayedTask(plugin, craftFuture);
            craftFuture.setTaskId(taskId);
        }
        return craftFuture;
    }

    public void cancelTask(int taskId) {
        syncedTasksLock.lock();
        try {
            synchronized (schedulerQueue) {
                mainThreadLock.lock();
                try {
                    Iterator<CraftTask> itr = schedulerQueue.keySet().iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getIdNumber() == taskId) {
                            itr.remove();
                        }
                    }
                    itr = mainThreadQueue.iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getIdNumber() == taskId) {
                            itr.remove();
                        }
                    }
                    itr = syncedTasks.iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getIdNumber() == taskId) {
                            itr.remove();
                        }
                    }
                } finally {
                    mainThreadLock.unlock();
                }
            }
        } finally {
            syncedTasksLock.unlock();
        }

        craftThreadManager.interruptTask(taskId);
    }

    public void cancelTasks(Plugin plugin) {
        syncedTasksLock.lock();
        try {
            synchronized (schedulerQueue) {
                mainThreadLock.lock();
                try {
                    Iterator<CraftTask> itr = schedulerQueue.keySet().iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getOwner().equals(plugin)) {
                            itr.remove();
                        }
                    }
                    itr = mainThreadQueue.iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getOwner().equals(plugin)) {
                            itr.remove();
                        }
                    }
                    itr = syncedTasks.iterator();
                    while (itr.hasNext()) {
                        CraftTask current = itr.next();
                        if (current.getOwner().equals(plugin)) {
                            itr.remove();
                        }
                    }
                } finally {
                    mainThreadLock.unlock();
                }
            }
        } finally {
            syncedTasksLock.unlock();
        }

        craftThreadManager.interruptTasks(plugin);
    }

    public void cancelAllTasks() {
        synchronized (schedulerQueue) {
            schedulerQueue.clear();
        }
        wipeMainThreadQueue();
        wipeSyncedTasks();

        craftThreadManager.interruptAllTasks();
    }

    public boolean isCurrentlyRunning(int taskId) {
        return craftThreadManager.isAlive(taskId);
    }

    public boolean isQueued(int taskId) {
        synchronized (schedulerQueue) {
            for (CraftTask current : schedulerQueue.keySet()) {
                if (current.getIdNumber() == taskId) {
                    return true;
                }
            }
            return false;
        }
    }

    public List<BukkitWorker> getActiveWorkers() {
        synchronized (craftThreadManager.workers) {
            List<BukkitWorker> workerList = new ArrayList<BukkitWorker>(craftThreadManager.workers.size());

            for (CraftWorker craftWorker : craftThreadManager.workers) {
                workerList.add((BukkitWorker) craftWorker);
            }
            return workerList;
        }
    }

    public List<BukkitTask> getPendingTasks() {
        List<CraftTask> taskList = null;
        syncedTasksLock.lock();
        try {
            synchronized (schedulerQueue) {
                mainThreadLock.lock();
                try {
                    taskList = new ArrayList<CraftTask>(mainThreadQueue.size() + syncedTasks.size() + schedulerQueue.size());
                    taskList.addAll(mainThreadQueue);
                    taskList.addAll(syncedTasks);
                    taskList.addAll(schedulerQueue.keySet());
                } finally {
                    mainThreadLock.unlock();
                }
            }
        } finally {
            syncedTasksLock.unlock();
        }
        List<BukkitTask> newTaskList = new ArrayList<BukkitTask>(taskList.size());

        for (CraftTask craftTask : taskList) {
            newTaskList.add((BukkitTask) craftTask);
        }
        return newTaskList;
    }

}
