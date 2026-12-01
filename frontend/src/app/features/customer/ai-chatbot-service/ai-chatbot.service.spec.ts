import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { vi } from 'vitest';
import { AI_CHAT_API, AiChatbotService, chatErrorMessage } from './ai-chatbot.service';

describe('AiChatbotService', () => {
  let service: AiChatbotService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    service = TestBed.inject(AiChatbotService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('sends the message in a JSON body, not the URL', () => {
    const answer = vi.fn();
    service.getResponse('Where is my parcel?').subscribe(answer);

    const request = http.expectOne(AI_CHAT_API);
    expect(request.request.method).toBe('POST');
    expect(request.request.urlWithParams).toBe(AI_CHAT_API);
    expect(request.request.body).toEqual({ message: 'Where is my parcel?' });
    request.flush({ answer: 'Open My Bookings.' });

    expect(answer).toHaveBeenCalledWith('Open My Bookings.');
  });

  it('shows the gateway message for a rate-limited request', () => {
    const failed = vi.fn();
    service.getResponse('Hello').subscribe({ error: failed });

    http.expectOne(AI_CHAT_API).flush(
      { answer: 'You have sent too many messages. Please wait 42 seconds and try again.', code: 'RATE_LIMITED' },
      { status: 429, statusText: 'Too Many Requests', headers: { 'Retry-After': '42' } },
    );

    expect(failed.mock.calls[0][0].message).toBe(
      'You have sent too many messages. Please wait 42 seconds and try again.',
    );
  });

  it('shows the gateway message for an overlong message', () => {
    const failed = vi.fn();
    service.getResponse('x').subscribe({ error: failed });

    http.expectOne(AI_CHAT_API).flush(
      { answer: 'Your message is too long. Please keep it to 1000 characters or fewer.', code: 'MESSAGE_TOO_LONG' },
      { status: 400, statusText: 'Bad Request' },
    );

    expect(failed.mock.calls[0][0].message).toContain('too long');
  });
});

describe('chatErrorMessage', () => {
  const httpError = (status: number, error: unknown = null) =>
    new HttpErrorResponse({ status, error, statusText: 'Error' });

  it('asks the user to sign in again when the session has ended', () => {
    expect(chatErrorMessage(httpError(401))).toContain('sign in again');
  });

  it('explains a 429 without a gateway body', () => {
    expect(chatErrorMessage(httpError(429))).toContain('too quickly');
  });

  it('never shows raw server error text', () => {
    expect(chatErrorMessage(httpError(500, 'java.lang.IllegalStateException at org.example'))).toBe(
      'The assistant is temporarily unavailable. Please try again.',
    );
    expect(chatErrorMessage(httpError(400, { answer: 'Internal detail', status: 400 }))).toBe(
      'The assistant is temporarily unavailable. Please try again.',
    );
    expect(chatErrorMessage(new Error('boom'))).toBe('The assistant is temporarily unavailable. Please try again.');
  });
});
