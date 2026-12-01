package com.steamwatcher.service;

import com.steamwatcher.dto.enums.Severity;
import com.steamwatcher.utils.ExceptionUtils;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;


@Service
@Scope("singleton")
public class SumoLogicService implements DisposableBean {

    private static final Logger LOGGER = LoggerFactory.getLogger(SumoLogicService.class);
    private static final ObjectMapper MAPPER = JsonMapper.builder().build();
    private static final int MAX_PENDING_SENDS = 1000;
    private static final int INFO_BATCH_SIZE = 10;
    private static final int WARNING_BATCH_SIZE = 5;
    private final RestService restService;
    private static final String LOG_FORMAT = "%s | %s: %s";

    @Value("${steamwatcher.aggregator.uri:}")
    public String uri;

    @Value("${steamwatcher.microservice-name:}")
    public String microserviceName;
    public static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private final List<String> infoQueue = new ArrayList<>();
    private final List<String> warningQueue = new ArrayList<>();

    /**
     * Single daemon worker with a bounded queue: callers never block on network I/O,
     * and logs are dropped (instead of blocking business threads) if Sumo Logic is unreachable for long.
     */
    private final ThreadPoolExecutor sender = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING_SENDS),
            runnable -> {
                Thread thread = new Thread(runnable, "sumologic-sender");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.DiscardPolicy());

    @Autowired
    public SumoLogicService(RestService restService) {
        this.restService = restService;
    }

    public void info(String jobName, String workerName, String message, String trace) {
        String logMessage = String.format(LOG_FORMAT, jobName, workerName, message);
        LOGGER.info(logMessage);
        LOGGER.info(trace);

        String jsonLog = generateJsonLog(jobName, workerName, message, trace, Severity.INFO);
        enqueue(infoQueue, jsonLog, INFO_BATCH_SIZE);
    }

    public void info(String jobName, String workerName, String message) {
        info(jobName, workerName, message, "");
    }

    public void warn(String jobName, String workerName, String message, String trace) {
        String logMessage = String.format(LOG_FORMAT, jobName, workerName, message);
        LOGGER.warn(logMessage);
        LOGGER.warn(trace);

        String jsonLog = generateJsonLog(jobName, workerName, message, trace, Severity.WARNING);
        enqueue(warningQueue, jsonLog, WARNING_BATCH_SIZE);
    }

    public void error(String jobName, String workerName, String message, String trace) {
        String logMessage = String.format(LOG_FORMAT, jobName, workerName, message);
        LOGGER.error(logMessage);
        LOGGER.error(trace);

        String jsonLog = generateJsonLog(jobName, workerName, message, trace, Severity.ERROR);
        submit(jsonLog);
    }

    public void error(String jobName, String workerName, String message, Exception exception) {
        StringWriter sw = new StringWriter();
        exception.printStackTrace(new PrintWriter(sw));
        String exceptionString = sw.toString();

        String trace = String.format("%s %n %s", exception.getMessage(), exceptionString);

        error(jobName, workerName, message, trace);
    }

    /**
     * Flushes pending batched logs and waits (bounded) for the sender to drain.
     */
    @Override
    public void destroy() {
        flush(infoQueue);
        flush(warningQueue);
        sender.shutdown();
        try {
            if (!sender.awaitTermination(10, TimeUnit.SECONDS)) {
                LOGGER.warn("Timed out while flushing logs to Sumo Logic on shutdown");
                sender.shutdownNow();
            }
        } catch (InterruptedException e) {
            sender.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Adds a log to the batch queue and hands the batch to the sender once it is full.
     * The lock only protects the in-memory queue, never network I/O.
     */
    private void enqueue(List<String> queue, String jsonLog, int batchSize) {
        String batch = null;
        synchronized (queue) {
            queue.add(jsonLog);
            if (queue.size() >= batchSize) {
                batch = drain(queue);
            }
        }
        if (batch != null) {
            submit(batch);
        }
    }

    private void flush(List<String> queue) {
        String batch;
        synchronized (queue) {
            batch = queue.isEmpty() ? null : drain(queue);
        }
        if (batch != null) {
            submit(batch);
        }
    }

    // must be called while holding the queue lock
    private String drain(List<String> queue) {
        StringBuilder groupedLog = new StringBuilder();
        for (var log : queue) {
            groupedLog.append(log).append("\n");
        }
        queue.clear();
        return groupedLog.toString();
    }

    private void submit(String log) {
        try {
            sender.execute(() -> sendLogs(log));
        } catch (RuntimeException e) {
            LOGGER.warn("Unable to schedule log delivery to Sumo Logic: {}", e.getMessage());
        }
    }

    private void sendLogs(String log) {
        try {

            if (uri == null || uri.isBlank()) {
                LOGGER.error("Sumo Logic url is empty!");
                return;
            }

            Request request = new Request.Builder()
                    .url(uri)
                    .method("POST", RequestBody.create(log, JSON))
                    .build();

            try (Response response = restService.executeRequest(request)) {
                if (!response.isSuccessful()) {
                    LOGGER.error("Error while sending logs to Sumo Logic!, server responded with {}", response.code());
                }
            }

        } catch (Exception e) {
            ExceptionUtils.printError(e, "Error while sending logs to Sumo Logic!", LOGGER);
        }
    }

    // package-private for testing
    String generateJsonLog(String jobName, String workerName, String message, String trace, Severity severity) {
        Map<String, Object> log = new LinkedHashMap<>();
        log.put("severity", severity.value);
        log.put("microservice", microserviceName);
        log.put("job", jobName);
        log.put("worker", workerName);
        log.put("message", message);
        log.put("trace", trace == null ? "" : trace);
        return MAPPER.writeValueAsString(log);
    }

}
