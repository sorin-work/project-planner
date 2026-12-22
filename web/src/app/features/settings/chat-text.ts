import { ChatChannel, ChatEvent, ChatFailure, ChatKind } from '../../core/models';
import { timeAgo } from '../../shared/dates';

export const CHAT_KINDS: Record<ChatKind, string> = { SLACK: 'Slack', MATTERMOST: 'Mattermost', DISCORD: 'Discord' };

/** What a webhook address of each chat begins with, and where its owner makes one. */
export const ADDRESS_HINTS: Record<ChatKind, string> = {
  SLACK: 'https://hooks.slack.com/services/… Made in Slack under Apps, Incoming Webhooks.',
  MATTERMOST: 'https://your-mattermost/hooks/… Made in Mattermost under Integrations, Incoming Webhooks.',
  DISCORD: 'https://discord.com/api/webhooks/… Made in the settings of the Discord channel, under Integrations, Webhooks.',
};

/** In the order of the boxes. */
export const CHAT_EVENTS: { event: ChatEvent; label: string }[] = [
  { event: 'TASK_DONE', label: 'A task was done' },
  { event: 'MILESTONE_REACHED', label: 'A milestone was reached' },
  { event: 'SCHEDULE', label: 'A project went off track or will end late' },
  { event: 'HOURS_BUDGET', label: 'A project used 80% or all of its hours budget' },
  { event: 'MONEY_BUDGET', label: 'A project used 80% or all of its money budget' },
  { event: 'TIMESHEET_SUBMITTED', label: 'A week was submitted' },
];

/** What a new channel starts with: everything but the amounts. */
export const DEFAULT_EVENTS: ChatEvent[] = CHAT_EVENTS.map((e) => e.event).filter((e) => e !== 'MONEY_BUDGET');

const SHORT: Record<ChatEvent, string> = {
  TASK_DONE: 'tasks done',
  MILESTONE_REACHED: 'milestones',
  SCHEDULE: 'schedule',
  HOURS_BUDGET: 'hours budget',
  MONEY_BUDGET: 'money budget',
  TIMESHEET_SUBMITTED: 'submitted weeks',
};

/** A week belongs to no project, so only a channel for all of them can hear about it. */
export function canHear(event: ChatEvent, projectId: number | null): boolean {
  return projectId === null || event !== 'TIMESHEET_SUBMITTED';
}

/** "Website: tasks done, schedule". */
export function hearsText(channel: ChatChannel): string {
  return `${channel.projectName ?? 'All projects'}: ${channel.events.map((e) => SHORT[e]).join(', ')}`;
}

const FAILURES: Record<ChatFailure, string> = {
  REMOVED: 'the webhook no longer exists. Make a new one and enter its address',
  REFUSED: 'the chat refused the message. The webhook may be switched off or not allowed to post there',
  RATE_LIMITED: 'the chat asked for a pause. What waits is sent after it',
  SERVER_ERROR: 'the chat had an error. It is tried again a few times',
  UNREACHABLE: 'the chat could not be reached. It is tried again a few times',
  UNREADABLE: "the stored address can't be read, because the server's secret was changed. Enter it again",
  NOT_ALLOWED: 'this server does not post to that host any more. Ask whoever runs it',
};

/** What the channel does at the moment, and whether somebody has to look at it. */
export function stateText(channel: ChatChannel, now: Date = new Date()): { text: string; bad: boolean } {
  if (channel.lastFailure) {
    const when = channel.lastFailureAt ? ` (${timeAgo(channel.lastFailureAt, now)})` : '';
    const start = channel.active ? 'The last message did not arrive' : 'Switched off. The last message did not arrive';
    return { text: `${start}${when}: ${FAILURES[channel.lastFailure]}.`, bad: true };
  }
  if (!channel.active) {
    return { text: 'Paused.', bad: false };
  }
  return { text: channel.lastSuccessAt ? `On. Last message ${timeAgo(channel.lastSuccessAt, now)}.` : 'On. Nothing sent yet.', bad: false };
}

/** For a channel that is off for a reason that a new address takes away: it is switched on with it. */
export function newAddressResumes(channel: ChatChannel): boolean {
  return !channel.active && (channel.lastFailure === 'REMOVED' || channel.lastFailure === 'UNREADABLE' || channel.lastFailure === 'NOT_ALLOWED');
}
