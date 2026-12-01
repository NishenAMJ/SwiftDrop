import { CommonModule, DatePipe } from '@angular/common';
import {
  AfterViewChecked,
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  ViewChild,
  computed,
  inject,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AI_CHAT_MAX_MESSAGE_LENGTH, AiChatbotService } from './ai-chatbot.service';

/** Show the remaining-characters hint once the draft is this close to the limit. */
const COUNTER_THRESHOLD = 100;

interface ChatMessage {
  id: number;
  text: string;
  author: 'user' | 'assistant';
  timestamp: Date;
}

@Component({
  selector: 'app-ai-chatbot-service',
  imports: [CommonModule, DatePipe, FormsModule],
  templateUrl: './ai-chatbot-service.component.html',
  styleUrl: './ai-chatbot-service.component.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AiChatbotServiceComponent implements AfterViewChecked {
  private readonly chatbotService = inject(AiChatbotService);
  private nextMessageId = 1;
  private shouldScroll = false;

  @ViewChild('messageList') private messageList?: ElementRef<HTMLElement>;

  readonly isOpen = signal(false);
  readonly draft = signal('');
  readonly messages = signal<ChatMessage[]>([]);
  readonly isTyping = signal(false);
  readonly validationMessage = signal<string | null>(null);
  readonly errorMessage = signal<string | null>(null);
  readonly lastFailedMessage = signal<string | null>(null);
  readonly currentTime = new Date();

  readonly maxLength = AI_CHAT_MAX_MESSAGE_LENGTH;
  readonly remainingCharacters = computed(() => this.maxLength - this.draft().length);
  readonly showCounter = computed(() => this.remainingCharacters() <= COUNTER_THRESHOLD);

  readonly quickActions = [
    'Track My Parcel',
    'Booking a Parcel',
    'Payment Methods',
    'Delivery Information',
    'Become a Merchant',
  ];

  ngAfterViewChecked(): void {
    if (this.shouldScroll && this.messageList) {
      this.messageList.nativeElement.scrollTop = this.messageList.nativeElement.scrollHeight;
      this.shouldScroll = false;
    }
  }

  toggleChat(): void {
    this.isOpen.update((open) => !open);
    if (this.isOpen() && this.messages().length === 0) {
      this.shouldScroll = true;
    }
  }

  closeChat(): void {
    this.isOpen.set(false);
  }

  sendQuickAction(action: string): void {
    this.sendMessage(action);
  }

  sendMessage(message = this.draft()): void {
    const trimmedMessage = message.trim();
    if (this.isTyping()) {
      return;
    }
    if (!trimmedMessage) {
      this.validationMessage.set('Please enter a message before sending.');
      return;
    }
    if (trimmedMessage.length > this.maxLength) {
      this.validationMessage.set(`Please keep your message to ${this.maxLength} characters or fewer.`);
      return;
    }

    this.validationMessage.set(null);
    this.errorMessage.set(null);
    this.lastFailedMessage.set(null);
    this.draft.set('');
    this.addMessage(trimmedMessage, 'user');
    this.isTyping.set(true);

    this.chatbotService.getResponse(trimmedMessage).subscribe({
      next: (response) => {
        this.isTyping.set(false);
        this.addMessage(response, 'assistant');
      },
      error: (error: unknown) => {
        this.isTyping.set(false);
        this.errorMessage.set(
          error instanceof Error && error.message
            ? error.message
            : 'The assistant is temporarily unavailable. Please try again.',
        );
        this.lastFailedMessage.set(trimmedMessage);
        this.shouldScroll = true;
      },
    });
  }

  retryLastMessage(): void {
    const failedMessage = this.lastFailedMessage();
    if (failedMessage) {
      this.sendMessage(failedMessage);
    }
  }

  onDraftChange(value: string): void {
    this.draft.set(value);
    if (value.trim()) {
      this.validationMessage.set(null);
    }
  }

  private addMessage(text: string, author: ChatMessage['author']): void {
    this.messages.update((messages) => [
      ...messages,
      {
        id: this.nextMessageId++,
        text,
        author,
        timestamp: new Date(),
      },
    ]);
    this.shouldScroll = true;
  }
}
