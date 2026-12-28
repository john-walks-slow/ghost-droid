declare global {
  interface DurableObjectId {}
  interface DurableObjectStub {
    fetch(request: Request): Promise<Response>;
  }
  interface DurableObjectNamespace {
    idFromName(name: string): DurableObjectId;
    get(id: DurableObjectId): DurableObjectStub;
  }
  interface SqlStorageCursor<T = Record<string, unknown>> {
    toArray(): T[];
    one(): T;
  }
  interface SqlStorage {
    exec<T = Record<string, unknown>>(query: string, ...bindings: unknown[]): SqlStorageCursor<T>;
  }
  interface DurableObjectStorage {
    get<T = unknown>(key: string): Promise<T | undefined>;
    put<T = unknown>(key: string, value: T): Promise<void>;
    delete(key: string): Promise<boolean>;
    setAlarm(scheduledTime: number | Date): Promise<void>;
    getAlarm(): Promise<number | null>;
    deleteAlarm(): Promise<void>;
    sql: SqlStorage;
  }
  interface DurableObjectState {
    storage: DurableObjectStorage;
    acceptWebSocket(ws: WebSocket, tags?: string[]): void;
    getWebSockets(tag?: string): WebSocket[];
    setWebSocketAutoResponse(pair: WebSocketRequestResponsePair): void;
  }
  class WebSocketRequestResponsePair {
    constructor(request: string, response: string);
  }
  class WebSocketPair {
    0: WebSocket;
    1: WebSocket;
  }
  interface WebSocket {
    accept(): void;
    serializeAttachment(attachment: unknown): void;
    deserializeAttachment(): unknown;
  }
  interface ResponseInit {
    webSocket?: WebSocket;
  }
}
export {};
