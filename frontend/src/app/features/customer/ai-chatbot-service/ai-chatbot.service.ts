import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, throwError } from 'rxjs';

export const AI_CHAT_API = '/api/v1/ai/chat';

/**
 * Longest message the gateway accepts by default (AI_CHAT_MAX_MESSAGE_LENGTH). The gateway
 * enforces its own configured limit; this only stops the user typing past the default.
 */
export const AI_CHAT_MAX_MESSAGE_LENGTH = 1000;

const UNAVAILABLE = 'The assistant is temporarily unavailable. Please try again.';

interface ChatResponse {
  answer: string;
  code?: string;
}

@Injectable({ providedIn: 'root' })
export class AiChatbotService {
  private readonly http = inject(HttpClient);

  /**
   * Sends one message as the signed-in user. The auth interceptor adds the access token;
   * the gateway rejects the call without one.
   */
  getResponse(message: string): Observable<string> {
    return this.http.post<ChatResponse>(AI_CHAT_API, { message }).pipe(
      map((response) => response.answer),
      catchError((error: unknown) => throwError(() => new Error(chatErrorMessage(error)))),
    );
  }
}

/** Turns a failed chat call into text that is safe to show the user. */
export function chatErrorMessage(error: unknown): string {
  if (!(error instanceof HttpErrorResponse)) {
    return UNAVAILABLE;
  }
  // The gateway's own chat responses carry a short, user-facing `answer`.
  if (typeof error.error?.answer === 'string' && typeof error.error?.code === 'string') {
    return error.error.answer;
  }
  if (error.status === 401) {
    return 'Your session has ended. Please sign in again to use the assistant.';
  }
  if (error.status === 429) {
    return 'You are sending messages too quickly. Please wait a moment and try again.';
  }
  return UNAVAILABLE;
}
