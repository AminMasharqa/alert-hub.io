// Alert Hub — MongoDB local dev init.
// Creates the `logs` collection with the JSON-schema validator, indexes,
// and 30-day TTL per ARCHITECTURE.md §2.10.2.
// The Logger service consumes alerthub.logs and writes here.

db = db.getSiblingDB('alerthub_logs');

db.createCollection('logs', {
    validator: {
        $jsonSchema: {
            bsonType: 'object',
            required: ['timestamp', 'serviceName', 'logLevel', 'message'],
            properties: {
                _id:         { bsonType: 'objectId' },
                timestamp:   { bsonType: 'date',   description: 'Event time at the emitting service (UTC)' },
                receivedAt:  { bsonType: 'date',   description: 'Time the Logger persisted the document' },
                serviceName: { bsonType: 'string', enum: ['loader','security','action','metric','processor',
                                                          'sender-email','sender-sms','user','evaluation'] },
                logLevel:    { bsonType: 'string', enum: ['TRACE','DEBUG','INFO','WARN','ERROR'] },
                message:     { bsonType: 'string' },
                loggerName:  { bsonType: 'string' },
                threadName:  { bsonType: 'string' },
                traceId:     { bsonType: 'string' },
                spanId:      { bsonType: 'string' },
                podName:     { bsonType: 'string' },
                context:     { bsonType: 'object', description: 'MDC key/values' },
                stackTrace:  { bsonType: 'string' }
            }
        }
    },
    validationLevel: 'moderate',
    validationAction: 'warn'         // never lose a log to schema drift
});

db.logs.createIndex({ timestamp: -1 });
db.logs.createIndex({ serviceName: 1, timestamp: -1 });
db.logs.createIndex({ logLevel: 1, timestamp: -1 });
db.logs.createIndex({ traceId: 1 });
db.logs.createIndex({ 'context.actionId': 1, timestamp: -1 }, { sparse: true });
db.logs.createIndex({ 'context.messageId': 1 }, { sparse: true });
db.logs.createIndex({ timestamp: 1 }, { expireAfterSeconds: 2592000 });  // 30-day TTL

// Quarantine for malformed events (per §2.10.4).
db.createCollection('logs_quarantine');
db.logs_quarantine.createIndex({ receivedAt: -1 });
db.logs_quarantine.createIndex({ receivedAt: 1 }, { expireAfterSeconds: 2592000 });
