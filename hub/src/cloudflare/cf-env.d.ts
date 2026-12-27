declare global {
  interface DurableObjectId {}
  interface DurableObjectStub {
    fetch(request: Request): Promise<Response>;
  }
  interface DurableObjectNamespace {
    idFromName(name: string): DurableObjectId;
    get(id: DurableObjectId): DurableObjectStub;
  }
  interface DurableObjectState {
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
