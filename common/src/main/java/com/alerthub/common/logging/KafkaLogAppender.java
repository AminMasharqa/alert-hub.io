package com.alerthub.common.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Logback appender that ships log events as JSON documents to Kafka.
 * Wired through an AsyncAppender (neverBlock=true) so a slow / down Kafka
 * drops log events rather than back-pressuring the request thread.
 *
 * Per ARCHITECTURE.md §4.3.3 and §4.3.4.
 */
public class KafkaLogAppender extends UnsynchronizedAppenderBase<ILoggingEvent> {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private String topic = "alerthub.logs";
    private String bootstrapServers;
    private String serviceName = "unknown";
    private boolean includeMdc = true;
    private boolean includeStackTrace = true;

    private Producer<String, String> producer;

    @Override
    public void start() {
        Properties props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        props.put(ProducerConfig.ACKS_CONFIG, "1");            // logs do not need acks=all
        props.put(ProducerConfig.LINGER_MS_CONFIG, 50);
        props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "snappy");
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 1000);   // never stall the log thread
        this.producer = new KafkaProducer<>(props);
        super.start();
    }

    @Override
    protected void append(ILoggingEvent event) {
        try {
            Map<String, Object> document = new LinkedHashMap<>();
            document.put("timestamp", Instant.ofEpochMilli(event.getTimeStamp()).toString());
            document.put("serviceName", serviceName);
            document.put("logLevel", event.getLevel().toString());
            document.put("message", event.getFormattedMessage());
            document.put("loggerName", event.getLoggerName());
            document.put("threadName", event.getThreadName());

            Map<String, String> mdc = event.getMDCPropertyMap();
            document.put("traceId", mdc.get("traceId"));
            document.put("spanId", mdc.get("spanId"));
            document.put("podName", System.getenv().getOrDefault("POD_NAME", "local"));

            if (includeMdc && !mdc.isEmpty()) {
                Map<String, String> context = new HashMap<>(mdc);
                context.remove("traceId");
                context.remove("spanId");
                document.put("context", context);
            }

            IThrowableProxy throwable = event.getThrowableProxy();
            if (includeStackTrace && throwable != null) {
                document.put("stackTrace", ThrowableProxyUtil.asString(throwable));
            }

            producer.send(new ProducerRecord<>(topic, serviceName,
                    MAPPER.writeValueAsString(document)));
        } catch (Exception ex) {
            addWarn("Log shipping failed; event dropped: " + ex.getMessage());
            // Never rethrow: a failure to log must not fail the request that produced it.
        }
    }

    @Override
    public void stop() {
        if (producer != null) {
            producer.flush();
            producer.close();
        }
        super.stop();
    }

    public void setTopic(String topic)                     { this.topic = topic; }
    public void setBootstrapServers(String bootstrap)      { this.bootstrapServers = bootstrap; }
    public void setServiceName(String serviceName)         { this.serviceName = serviceName; }
    public void setIncludeMdc(boolean includeMdc)          { this.includeMdc = includeMdc; }
    public void setIncludeStackTrace(boolean include)      { this.includeStackTrace = include; }
}
