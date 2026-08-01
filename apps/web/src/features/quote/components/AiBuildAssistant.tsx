import { type CSSProperties, type FormEvent, type ReactNode, memo, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useLocation, useNavigate } from 'react-router-dom';
import { ArrowDown, ArrowRight, BarChart3, Bot, CheckCircle2, Download, LifeBuoy, MessageSquarePlus, Send, ShoppingCart, Sparkles, X } from 'lucide-react';
import { useLockedPageScroll } from '../../../hooks/useHiddenPageScrollbar';
import { useStickToBottom } from '../../../hooks/useStickToBottom';
import { AUTH_CHANGED_EVENT, ApiError, clearToken, getToken } from '../../../lib/api';
import { AI_BUILD_ASSISTANT_CLOSE_EVENT, AI_BUILD_ASSISTANT_OPEN_EVENT, AI_BUILD_ASSISTANT_TOGGLE_EVENT, SUPPORT_CHAT_CLOSE_EVENT, SUPPORT_CHAT_OPEN_EVENT, requestPerfCompare, setAiAssistantOpen, type AiAssistantOpenDetail } from '../../../lib/events';
import { handlePartImageError, partImageUrl, specRows } from '../../parts/partDisplay';
import { applyAiBuildToQuoteDraft, getCurrentQuoteDraft, getPart, putQuoteDraftItem } from '../../parts/partsApi';
import type { PartRow, QuoteDraft } from '../../parts/types';
import { downloadPcAgentForCurrentUser } from '../../support/agentDownload';
import { ensurePcAgentConnected, type PcAgentConnectionPhase } from '../../support/pcAgentLauncher';
import { requestPcAgentDiagnosis } from '../../support/supportApi';
import { AiChatPendingBubble } from './AiChatPendingBubble';
import { applicationKindForBuild, startAiDraftApplicationFeedback } from './AiDraftApplicationFeedbackCoordinator';
import {
  AI_ASSISTANT_SESSION_CHANGED_EVENT,
  PART_CATEGORY_LABELS,
  clearLegacyAiStorage,
  createAiMessageId,
  getAiStorageOwnerKey,
  mergeAiBuildHistory,
  navigationRouteFrom,
  partRecommendationFrom,
  readPerformanceView,
  normalizeAiBuilds,
  type AiQuickReplyKind,
  normalizeAiRecommendedBuild,
  readAssistantSession,
  recentBuildsForChatContext,
  resetAssistantConversation,
  saveAssistantSession,
  saveSelectedAiBuild,
  type AiAssessmentContext,
  type AiPartRecommendation,
  type AiAssistantSession,
  type AiBuildAssessment,
  type AiChatMessage,
  type AiBoardFocus,
  type AiDraftHistoryCommand,
  type AiPerformanceSimulation,
  type AiQuickReplyCommand,
  type AiRecommendedBuild,
  type AiSupportGuidance,
  type BuildGraphFocus,
  type PartCategory
} from '../aiSelection';
import { buildChat, getBuildChatContextProgress, resetBuildChatSession, resolveBuildGraph, type AiChatContextProgress } from '../quoteApi';

type AiBuildAssistantProps = {
  surface?: 'home' | 'self-quote';
  variant?: 'floating' | 'embedded';
  onBoardFocus?: (focus: AiBoardFocus) => void;
  onDraftHistory?: (command: AiDraftHistoryCommand) => void;
};

type AiChatMessageSize = 'default' | 'large';

type CenterScrollbarState = {
  canScroll: boolean;
  visible: boolean;
  thumbHeight: number;
  thumbTop: number;
};

const LOGIN_REQUIRED_MESSAGE = '로그인이 필요합니다. 다시 로그인해 주세요.';
const GENERIC_SUBMIT_ERROR_MESSAGE = 'AI 추천 API 호출에 실패했습니다. 잠시 후 다시 시도해 주세요.';

const ASSISTANT_DESKTOP_QUERY = '(min-width: 768px)';
const CENTER_SCROLLBAR_TRACK_TOP = 8;
const CENTER_SCROLLBAR_TRACK_BOTTOM = 12;
const CENTER_SCROLLBAR_MIN_THUMB_HEIGHT = 32;
const CENTER_SCROLLBAR_HIDE_DELAY_MS = 700;

type NaturalApplyResolution =
  | { status: 'READY'; build: AiRecommendedBuild }
  | { status: 'MISSING' | 'AMBIGUOUS' | 'BLOCKED' };

function isNaturalApplyCommand(message: string) {
  const compact = message
    .toLowerCase()
    .replace(/[^\p{L}\p{N}]+/gu, '');
  const directApply = /^(?:(?:이|그|해당)(?:거|걸|변경안|조합)(?:으?로)?)?(?:바로)?(?:적용|반영)(?:해)?(?:줘|주세요)$/;
  const referentialReplace = /^(?:이거|이걸|그거|그걸|이변경안|그변경안|이조합|그조합)(?:으?로)?(?:바꿔|교체해)(?:줘|주세요)$/;
  return directApply.test(compact) || referentialReplace.test(compact);
}

function resolveNaturalApplyBuild(session: AiAssistantSession): NaturalApplyResolution {
  const lastMessage = session.messages[session.messages.length - 1];
  if (!lastMessage || lastMessage.role !== 'assistant' || !lastMessage.builds?.length) {
    return { status: 'MISSING' };
  }
  if (lastMessage.builds.length !== 1) {
    return { status: 'AMBIGUOUS' };
  }
  const build = normalizeAiRecommendedBuild(lastMessage.builds[0]);
  if (!build.items.length || build.toolResults?.some((result) => result.status === 'FAIL')) {
    return { status: 'BLOCKED' };
  }
  return { status: 'READY', build };
}

// 서버가 자동 반영을 보장하는 badge는 size FAIL 복구(AUTO_APPLY_VERIFIED_REPAIR)뿐이다.
// 케이스 '추천'(여유 개선)은 미리보기+적용 확인 계약이라 badge 없이 일반 카드로 내려온다.
function isVerifiedAutoApplyBuild(build: AiRecommendedBuild) {
  return build.badges.includes('AUTO_APPLY_VERIFIED_REPAIR');
}

function withAutoApplyChangeReceipt(build: AiRecommendedBuild, draft: QuoteDraft): AiRecommendedBuild {
  const itemLabel = (items: Array<{ name: string; quantity: number }>) => items.length
    ? items.map((item) => `${item.name}${item.quantity > 1 ? ` ×${item.quantity}` : ''}`).join(', ')
    : '없음';
  return {
    ...build,
    displayChangeReceipt: {
      beforeTotalPrice: draft.totalPrice,
      afterTotalPrice: build.totalPrice,
      changes: build.appliedPartCategories.map((category) => ({
        category,
        beforeLabel: itemLabel(draft.items.filter((item) => item.category === category)),
        afterLabel: itemLabel(build.items.filter((item) => item.category === category))
      }))
    }
  };
}

const FAST_CATEGORY_ROUTE_TERMS: Array<[PartCategory, string[]]> = [
  ['MOTHERBOARD', ['메인보드', '마더보드', 'motherboard']],
  ['COOLER', ['쿨러', 'cooler']],
  ['STORAGE', ['ssd', '스토리지', '저장장치', 'storage']],
  ['PSU', ['파워', 'psu', '전원공급장치']],
  ['CASE', ['케이스', 'case']],
  ['GPU', ['gpu', '그래픽카드', '그래픽 카드', '글카', '지피유']],
  ['CPU', ['cpu', '씨피유', '씨퓨', '프로세서']],
  ['RAM', ['ram', '램', '메모리']]
];

function fastCategoryRouteIntent(message: string): PartCategory | null {
  const normalized = message.toLowerCase().replace(/\s+/g, ' ').trim();
  if (!/(보여\s*줘|열어\s*줘|화면|목록|카테고리|이동)/.test(normalized)) return null;
  if (/(추천|후보|바꿔|교체|담아|넣어|빼|삭제|추가|성능|프레임|fps|비교|위치|어디|상세|상품\s*페이지|제품\s*페이지)/.test(normalized)) return null;
  if (/(rtx|지포스|라이젠|ryzen|core|m\.2|nvme|\d{3,})/i.test(normalized)) return null;

  const matches = FAST_CATEGORY_ROUTE_TERMS
    .filter(([, terms]) => terms.some((term) => normalized.includes(term)))
    .map(([category]) => category);
  return matches.length === 1 ? matches[0] : null;
}

/**
 * 현재 주소를 서버가 내려주는 route 문자열과 같은 모양(`/경로?쿼리`)으로 만든다.
 * '지금 있는 곳과 완전히 같은 곳'인지 한 곳에서만 판정하기 위한 기준선이다.
 */
function currentRouteKey(location: { pathname: string; search: string }) {
  return `${location.pathname}${location.search}`;
}

export function AiBuildAssistant({ surface = 'home', variant = 'floating', onBoardFocus, onDraftHistory }: AiBuildAssistantProps) {
  const navigate = useNavigate();
  // 늦게 도착한 응답이 화면을 낚아채지 않도록 '보낼 때 있던 화면'과 '지금 화면'을 비교한다.
  const location = useLocation();
  const queryClient = useQueryClient();
  const messagesEndRef = useRef<HTMLDivElement | null>(null);
  const centerMessagesScrollRef = useRef<HTMLDivElement | null>(null);
  // 답변이 자라는 동안 최신 글자까지 따라가되, 사용자가 위로 올려 읽는 중에는 멈추고 버튼으로 되돌린다.
  const stickToBottom = useStickToBottom();
  // 중앙 모달은 스크롤 컨테이너에 ref 두 개(커스텀 스크롤바용 + 추적용)를 물려야 한다.
  // 인라인 화살표로 넘기면 렌더마다 ref가 detach/attach 되어 읽던 위치가 바닥으로 초기화된다 —
  // useCallback으로 고정해 노드가 실제로 바뀔 때만 재부착되게 한다.
  const stickToBottomContainerRef = stickToBottom.containerRef;
  const centerMessagesRef = useCallback((node: HTMLDivElement | null) => {
    centerMessagesScrollRef.current = node;
    stickToBottomContainerRef(node);
  }, [stickToBottomContainerRef]);
  const centerScrollbarHideTimerRef = useRef<number | null>(null);
  const centerScrollbarVisibleRef = useRef(false);
  const isEmbedded = variant === 'embedded';
  const [open, setOpen] = useState(isEmbedded);
  const [placement, setPlacement] = useState<NonNullable<AiAssistantOpenDetail['placement']>>('side');
  const isPanelOpen = isEmbedded || open;
  const [isDesktopAssistant, setIsDesktopAssistant] = useState(() => (
    typeof window === 'undefined' ? true : window.matchMedia(ASSISTANT_DESKTOP_QUERY).matches
  ));
  const [prompt, setPrompt] = useState('');
  const [session, setSession] = useState(() => readAssistantSession());
  const sessionRef = useRef(session);
  const [isSending, setIsSending] = useState(false);
  const [isResettingConversation, setIsResettingConversation] = useState(false);
  // 응답 대기 임시 버블. 300ms 이내 응답에는 띄우지 않아 깜빡임을 막는다(pendingVisible 게이트).
  // 세션에 저장하지 않고 React 상태로만 둬서 새로고침 시 유령 버블이 남지 않게 한다.
  const [pending, setPending] = useState<{ id: string; excerpt: string } | null>(null);
  const [pendingVisible, setPendingVisible] = useState(false);
  const activeRequestRef = useRef<string | null>(null);
  // 응답이 돌아온 '그 순간'의 사실들 — sendMessage는 await를 건너므로 클로저 값이 아니라 ref로 읽어야 한다.
  // (1) 지금 화면 (2) 패널이 아직 열려 있는지 (3) 이 어시스턴트가 아직 살아 있는지.
  const locationRef = useRef(location);
  const openRef = useRef(open);
  const assistantMountedRef = useRef(true);
  const pendingTimerRef = useRef<number | null>(null);
  // 방금 도착한 assistant 답변만 문장 단위로 순차 노출한다. 세션 복원/과거 메시지는 애니메이션하지 않는다.
  const [revealMessageId, setRevealMessageId] = useState<string | null>(null);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [applyError, setApplyError] = useState<string | null>(null);
  const [failedBuild, setFailedBuild] = useState<AiRecommendedBuild | null>(null);
  const [applyingBuildId, setApplyingBuildId] = useState<string | null>(null);
  const [pendingAutoApplyBuild, setPendingAutoApplyBuild] = useState<AiRecommendedBuild | null>(null);
  const autoApplyBuildRef = useRef<string | null>(null);
  const [runningQuickReplyCommandId, setRunningQuickReplyCommandId] = useState<string | null>(null);
  const [pendingSubmit, setPendingSubmit] = useState<{
    text: string;
    assessmentContext?: AiAssessmentContext;
    quickReplySource?: AiQuickReplyKind;
  } | null>(null);
  const [centerScrollbar, setCenterScrollbar] = useState<CenterScrollbarState>({
    canScroll: false,
    visible: false,
    thumbHeight: CENTER_SCROLLBAR_MIN_THUMB_HEIGHT,
    thumbTop: 0
  });
  const hasToken = Boolean(getToken());
  useLockedPageScroll(open && placement === 'center');
  // 패널을 실제로 연 뒤에만 현재 견적(드래프트)을 미리 받는다. 전역 렌더라 로그인만으로
  // 모든 페이지에서 draft API가 선행되던 것을 없앤다. 완성/시뮬레이션 요청은 패널 open 시점에
  // 이미 prefetch돼 있어 체감 저하가 없고, 예산/미지원/명확화는 draft 없이 즉시 전송된다.
  const quoteDraftQuery = useQuery({
    queryKey: ['quote-draft', 'current'],
    queryFn: getCurrentQuoteDraft,
    enabled: hasToken && isPanelOpen
  });
  const contextProgressQuery = useQuery({
    queryKey: ['ai-build-chat', 'context-progress'],
    queryFn: getBuildChatContextProgress,
    enabled: hasToken && isPanelOpen,
    refetchInterval: isSending ? 250 : false,
    refetchOnWindowFocus: false,
    retry: false
  });

  useEffect(() => {
    if (typeof window === 'undefined') return undefined;
    const mediaQuery = window.matchMedia(ASSISTANT_DESKTOP_QUERY);
    const handleChange = () => setIsDesktopAssistant(mediaQuery.matches);
    handleChange();
    mediaQuery.addEventListener('change', handleChange);
    return () => {
      mediaQuery.removeEventListener('change', handleChange);
    };
  }, []);

  useEffect(() => {

    const openAssistant = (event: Event) => {
      const detail = (event as CustomEvent<AiAssistantOpenDetail>).detail;
      const nextPlacement = detail?.placement ?? 'side';
      setPlacement(nextPlacement);

      if (!isDesktopAssistant) {
        window.dispatchEvent(new Event(SUPPORT_CHAT_CLOSE_EVENT));
      }
      setOpen(true);
      if (detail?.prefill) {
        if (detail.autoSubmit) {
          setPendingSubmit({ text: detail.prefill, assessmentContext: detail.assessmentContext });
          window.requestAnimationFrame(() => {
            document.querySelector('[data-testid="ai-chatbot-panel"]')?.scrollIntoView({
              behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth',
              block: 'nearest'
            });
          });
        } else {
          setPrompt(detail.prefill);
        }
      }
    };
    const toggleAssistant = () => setOpen((current) => {
      const nextOpen = !current;
      if (nextOpen) {
        setPlacement('side');
      }
      if (nextOpen && !isDesktopAssistant) {
        window.dispatchEvent(new Event(SUPPORT_CHAT_CLOSE_EVENT));
      }
      return nextOpen;
    });
    const closeAssistant = () => {
      if (!isEmbedded) {
        setOpen(false);
      }
    };
    const closeForSupportChat = () => {
      if (!isDesktopAssistant) {
        setOpen(false);
      }
    };
    window.addEventListener(AI_BUILD_ASSISTANT_OPEN_EVENT, openAssistant);
    window.addEventListener(AI_BUILD_ASSISTANT_TOGGLE_EVENT, toggleAssistant);
    window.addEventListener(AI_BUILD_ASSISTANT_CLOSE_EVENT, closeAssistant);
    window.addEventListener(SUPPORT_CHAT_OPEN_EVENT, closeForSupportChat);
    return () => {
      window.removeEventListener(AI_BUILD_ASSISTANT_OPEN_EVENT, openAssistant);
      window.removeEventListener(AI_BUILD_ASSISTANT_TOGGLE_EVENT, toggleAssistant);
      window.removeEventListener(AI_BUILD_ASSISTANT_CLOSE_EVENT, closeAssistant);
      window.removeEventListener(SUPPORT_CHAT_OPEN_EVENT, closeForSupportChat);
    };
  }, [isDesktopAssistant, isEmbedded]);

  useEffect(() => {
    locationRef.current = location;
  }, [location]);

  useEffect(() => {
    openRef.current = open;
  }, [open]);

  // StrictMode 개발 이중 마운트에서도 살아나도록 본문에서 다시 true로 세운다.
  useEffect(() => {
    assistantMountedRef.current = true;
    return () => {
      assistantMountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setAiAssistantOpen(!isEmbedded && open);
  }, [open, isEmbedded]);

  useEffect(() => {
    if (typeof document === 'undefined') return undefined;
    const shouldDock = !isEmbedded && open && placement === 'side' && isDesktopAssistant;
    document.documentElement.classList.toggle('ai-assistant-side-open', shouldDock);
    return () => {
      document.documentElement.classList.remove('ai-assistant-side-open');
    };
  }, [isDesktopAssistant, isEmbedded, open, placement]);

  useEffect(() => {
    return () => setAiAssistantOpen(false);
  }, []);

  useEffect(() => {
    const syncSession = () => {
      clearLegacyAiStorage();
      const previousSession = sessionRef.current;
      const nextSession = readAssistantSession();
      const updatedAssistantMessage = nextSession.messages.find((nextMessage) => {
        if (nextMessage.role !== 'assistant') return false;
        const previousMessage = previousSession.messages.find((message) => message.id === nextMessage.id);
        return previousMessage?.role === 'assistant' && previousMessage.text !== nextMessage.text;
      });
      sessionRef.current = nextSession;
      setSession(nextSession);
      if (updatedAssistantMessage) {
        setRevealMessageId(updatedAssistantMessage.id);
      }
    };
    syncSession();
    window.addEventListener(AI_ASSISTANT_SESSION_CHANGED_EVENT, syncSession);
    window.addEventListener(AUTH_CHANGED_EVENT, syncSession);
    window.addEventListener('storage', syncSession);
    return () => {
      window.removeEventListener(AI_ASSISTANT_SESSION_CHANGED_EVENT, syncSession);
      window.removeEventListener(AUTH_CHANGED_EVENT, syncSession);
      window.removeEventListener('storage', syncSession);
    };
  }, []);

  // 패널을 열면 최신 대화부터 보여준다. 이후 답변이 자라는 동안의 추적은 useStickToBottom이 맡는다 —
  // 여기서 메시지 개수/updatedAt까지 보면 사용자가 위로 올려 읽는 중에도 강제로 끌어내리게 된다.
  useEffect(() => {
    if (!isPanelOpen) return;
    stickToBottom.scrollToBottom();
  }, [isPanelOpen, stickToBottom.scrollToBottom]);

  const updateCenterScrollbar = useCallback((visible: boolean) => {
    centerScrollbarVisibleRef.current = visible;
    const element = centerMessagesScrollRef.current;
    if (!element) {
      centerScrollbarVisibleRef.current = false;
      setCenterScrollbar((current) => ({ ...current, canScroll: false, visible: false }));
      return;
    }

    const scrollableHeight = element.scrollHeight - element.clientHeight;
    if (scrollableHeight <= 1) {
      centerScrollbarVisibleRef.current = false;
      setCenterScrollbar((current) => ({ ...current, canScroll: false, visible: false, thumbTop: 0 }));
      return;
    }

    const trackHeight = Math.max(
      CENTER_SCROLLBAR_MIN_THUMB_HEIGHT,
      element.clientHeight - CENTER_SCROLLBAR_TRACK_TOP - CENTER_SCROLLBAR_TRACK_BOTTOM
    );
    const thumbHeight = Math.max(
      CENTER_SCROLLBAR_MIN_THUMB_HEIGHT,
      Math.round((element.clientHeight / element.scrollHeight) * trackHeight)
    );
    const availableTravel = Math.max(0, trackHeight - thumbHeight);
    const thumbTop = Math.round((element.scrollTop / scrollableHeight) * availableTravel);

    setCenterScrollbar({
      canScroll: true,
      visible,
      thumbHeight,
      thumbTop
    });
  }, []);

  const revealCenterScrollbar = useCallback(() => {
    updateCenterScrollbar(true);
    if (centerScrollbarHideTimerRef.current !== null) {
      window.clearTimeout(centerScrollbarHideTimerRef.current);
    }
    centerScrollbarHideTimerRef.current = window.setTimeout(() => {
      updateCenterScrollbar(false);
      centerScrollbarHideTimerRef.current = null;
    }, CENTER_SCROLLBAR_HIDE_DELAY_MS);
  }, [updateCenterScrollbar]);

  useEffect(() => {
    return () => {
      if (centerScrollbarHideTimerRef.current !== null) {
        window.clearTimeout(centerScrollbarHideTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    if (!open || placement !== 'center') {
      centerScrollbarVisibleRef.current = false;
      setCenterScrollbar((current) => ({ ...current, visible: false }));
      return;
    }

    const frameId = window.requestAnimationFrame(() => updateCenterScrollbar(false));
    return () => window.cancelAnimationFrame(frameId);
  }, [open, placement, session.messages.length, updateCenterScrollbar]);

  useEffect(() => {
    if (!pendingSubmit || isSending) return;
    const submission = pendingSubmit;
    setPendingSubmit(null);
    void sendMessage(submission.text, submission.assessmentContext, submission.quickReplySource);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pendingSubmit, isSending]);

  useEffect(() => () => {
    if (pendingTimerRef.current !== null) window.clearTimeout(pendingTimerRef.current);
  }, []);

  async function submitPrompt(event: FormEvent) {
    event.preventDefault();
    await sendMessage(prompt);
  }

  // 서버가 내려준 이동을 '따라가도 되는가'를 상태로만 판정한다.
  // 늦게 온 응답(다른 질문의 답 / 사용자가 닫은 뒤 / 다른 화면으로 간 뒤 / 언마운트 뒤)은
  // 답변만 대화에 남기고 화면은 건드리지 않는다 — 답을 버리는 게 아니라 이동만 포기한다.
  function canFollowNavigation(requestId: string, sentFromPathname: string) {
    if (!assistantMountedRef.current) return false;
    if (activeRequestRef.current !== requestId) return false;
    if (!isEmbedded && !openRef.current) return false;
    return locationRef.current.pathname === sentFromPathname;
  }

  async function sendMessage(
    rawPrompt: string,
    assessmentContext?: AiAssessmentContext,
    quickReplySource?: AiQuickReplyKind
  ) {
    const nextPrompt = rawPrompt.trim();
    if (!nextPrompt || isSending || isResettingConversation || applyingBuildId) return;

    const ownerKey = getAiStorageOwnerKey();
    if (!getToken() || !ownerKey) {
      setSubmitError(LOGIN_REQUIRED_MESSAGE);
      return;
    }

    const now = new Date().toISOString();
    const baseSession = readAssistantSession(ownerKey);
    const userMessage: AiChatMessage = {
      id: createAiMessageId('user'),
      role: 'user',
      text: nextPrompt,
      createdAt: now,
      kind: 'general'
    };
    const optimisticSession = {
      ...baseSession,
      messages: [...baseSession.messages, userMessage],
      updatedAt: now
    };
    setSession(optimisticSession);
    saveAssistantSession(optimisticSession, ownerKey);
    setPrompt('');
    setSubmitError(null);

    if (isNaturalApplyCommand(nextPrompt)) {
      await applyBuildFromNaturalCommand(baseSession, optimisticSession, ownerKey);
      return;
    }

    const fastCategory = fastCategoryRouteIntent(nextPrompt);
    if (fastCategory) {
      const responseTime = new Date().toISOString();
      const assistantMessage: AiChatMessage = {
        id: createAiMessageId('route'),
        role: 'assistant',
        text: `${PART_CATEGORY_LABELS[fastCategory]} 부품 화면으로 이동했습니다.`,
        createdAt: responseTime,
        kind: 'general'
      };
      const nextSession = {
        ...optimisticSession,
        messages: [...optimisticSession.messages, assistantMessage],
        updatedAt: responseTime
      };
      setSession(nextSession);
      saveAssistantSession(nextSession, ownerKey);
      const fastRoute = `/self-quote?category=${fastCategory}`;
      if (fastRoute !== currentRouteKey(location)) {
        navigate(fastRoute);
      }
      return;
    }

    setIsSending(true);
    // 사용자가 직접 보낸 질문은 위로 올려 읽던 중이어도 바닥으로 데려간다(본인이 시작한 행동).
    // AI가 스스로 자라는 답변만 "끌어내리지 않음" 규칙의 대상이다.
    stickToBottom.scrollToBottom();

    // 응답 대기 표시 arm — fastCategory route는 위에서 이미 return했으므로 여기까지 오지 않는다.
    // 300ms 타이머가 발화하기 전에 응답이 오면 finally가 타이머를 지워 버블이 뜨지 않는다.
    const requestId = createAiMessageId('pending');
    activeRequestRef.current = requestId;
    // 이 질문을 보낼 때 사용자가 보고 있던 화면. 응답 시점에 이게 바뀌어 있으면 이동하지 않는다.
    const sentFromPathname = location.pathname;
    const excerpt = nextPrompt.length > 30 ? `${nextPrompt.slice(0, 30)}…` : nextPrompt;
    setPending({ id: requestId, excerpt });
    setPendingVisible(false);
    if (pendingTimerRef.current !== null) window.clearTimeout(pendingTimerRef.current);
    pendingTimerRef.current = window.setTimeout(() => {
      if (activeRequestRef.current === requestId) setPendingVisible(true);
    }, 300);

    try {
      // 셀프견적에서는 어떤 후속 질문도 현재 장바구니와 충돌할 수 있으므로 최신 draft를 항상 보낸다.
      // 홈의 문맥 없는 전체 견적 추천만 draft 없이 보내 shared cache 이점을 유지한다.
      const shouldAttachDraft = surface === 'self-quote' || needsDraftContext(nextPrompt);
      const currentQuoteDraft = shouldAttachDraft
        ? quoteDraftQuery.data ?? await queryClient.fetchQuery({
          queryKey: ['quote-draft', 'current'],
          queryFn: getCurrentQuoteDraft
        })
        : undefined;
      const response = await buildChat({
        message: nextPrompt,
        currentBuilds: recentBuildsForChatContext(baseSession),
        currentQuoteDraft,
        // PART_CANDIDATE_PANEL은 두 화면 모두 선언한다 — 홈에서 물어도 셀프견적으로 옮겨
        // 패널을 열기 때문이다. 이 신호가 있어야 서버가 상품 나열을 패널에 넘기고 말풍선을 줄인다.
        // "배그 화면을 더 부드럽게"에는 목표 수치가 없다 — 지금 성능 패널이 보여주는 게임·해상도가
        // 기준이어야 답이 화면과 맞는다. FPS 숫자는 보내지 않는다(서버가 draft와 DB 근거로 다시 계산).
        uiContext: surface === 'self-quote'
          ? {
              surface: 'SELF_QUOTE',
              capabilities: ['BOARD_PART_FOCUS', 'PART_CANDIDATE_PANEL', 'GAME_PERFORMANCE_COMPARE', 'QUOTE_DRAFT_HISTORY'],
              performance: readPerformanceView()
            }
          : { surface: 'HOME', capabilities: ['PART_CANDIDATE_PANEL'] },
        assessmentContext,
        quickReplySource
      });
      const boardFocus = normalizeBoardFocus(response.boardFocus);
      if (boardFocus && onBoardFocus) {
        onBoardFocus(boardFocus);
      }
      if (response.draftHistory?.type === 'QUOTE_DRAFT_HISTORY' && onDraftHistory) {
        onDraftHistory(response.draftHistory);
      }

      const responseTime = new Date().toISOString();
      const normalizedResponseBuilds = response.builds?.length ? normalizeAiBuilds(response.builds) : undefined;
      const partRecommendation = partRecommendationFrom(response) ?? undefined;
      const responseBuilds = normalizedResponseBuilds?.map((build) => (
        currentQuoteDraft && isVerifiedAutoApplyBuild(build)
          ? withAutoApplyChangeReceipt(build, currentQuoteDraft)
          : build
      ));
      const latestBuilds = responseBuilds ? mergeAiBuildHistory(responseBuilds, baseSession.latestBuilds) : baseSession.latestBuilds;
      const latestGraphFocus = graphFocusFromResponse(response, nextPrompt);
      const assistantMessage: AiChatMessage = {
        id: createAiMessageId(response.answerType.toLowerCase()),
        role: 'assistant',
        text: response.message,
        createdAt: responseTime,
        kind: messageKind(response.answerType),
        builds: responseBuilds,
        simulation: response.simulation ?? undefined,
        buildAssessment: response.buildAssessment ?? undefined,
        supportGuidance: response.supportGuidance ?? undefined,
        partRecommendation,
        warnings: response.warnings ?? [],
        quickReplies: response.quickReplies ?? undefined,
        quickReplyKind: response.quickReplyKind ?? undefined,
        quickReplyCommands: response.quickReplyCommands ?? undefined
      };
      const nextSession = {
        messages: [...optimisticSession.messages, assistantMessage],
        latestBuilds,
        savedBuildIds: baseSession.savedBuildIds,
        latestGraphFocus,
        latestActiveBuildId: responseBuilds?.find((build) => build.tier === 'balanced')?.id
          ?? responseBuilds?.[0]?.id
          ?? baseSession.latestActiveBuildId
          ?? latestBuilds[1]?.id
          ?? latestBuilds[0]?.id,
        updatedAt: responseTime
      };
      setSession(nextSession);
      saveAssistantSession(nextSession, ownerKey);
      setRevealMessageId(assistantMessage.id);
      // "상세페이지로 이동할게요"라고 답했으면 실제로 이동한다. 답변은 이미 세션에 저장했으므로
      // 이동한 화면에서도 그대로 남는다(위 카테고리 즉시 이동 경로와 같은 방식).
      // 패널을 먼저 닫아야 한다 — 중앙 모달은 fixed inset-0 전체화면이라 열린 채로 두면
      // 도착한 화면을 그대로 덮어, 사용자 눈에는 이동이 일어나지 않은 것과 똑같이 보인다.
      const navigationRoute = navigationRouteFrom(response);
      if (navigationRoute && !partRecommendation && canFollowNavigation(requestId, sentFromPathname)) {
        if (!isEmbedded) {
          setOpen(false);
        }
        // 이미 그 주소에 서 있으면 다시 밀어 넣지 않는다 — 화면은 그대로인데 뒤로가기만 한 번 더
        // 눌러야 하는 히스토리가 쌓인다. 경로가 같아도 검색어(q)가 다르면 다른 화면이므로 이동한다.
        if (navigationRoute !== currentRouteKey(locationRef.current)) {
          navigate(navigationRoute);
        }
      }
      const verifiedRepairBuild = responseBuilds?.length === 1
        && isVerifiedAutoApplyBuild(responseBuilds[0])
        ? responseBuilds[0]
        : null;
      if (verifiedRepairBuild) {
        setPendingAutoApplyBuild(verifiedRepairBuild);
      }
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        saveAssistantSession(baseSession, ownerKey);
        clearToken();
        setSession(readAssistantSession(null));
        setSubmitError(LOGIN_REQUIRED_MESSAGE);
        return;
      }
      setSubmitError(GENERIC_SUBMIT_ERROR_MESSAGE);
    } finally {
      // 이 요청이 아직 최신이면 대기 버블을 정리한다(응답/오류로 교체). 늦게 도착한 이전 요청은
      // activeRequestRef가 달라 최신 UI를 덮지 않는다. 실제 응답이 오는 즉시 교체하며 인위 지연은 없다.
      if (pendingTimerRef.current !== null) {
        window.clearTimeout(pendingTimerRef.current);
        pendingTimerRef.current = null;
      }
      if (activeRequestRef.current === requestId) {
        activeRequestRef.current = null;
        setPending(null);
        setPendingVisible(false);
      }
      if (getToken()) {
        void contextProgressQuery.refetch();
      }
      setIsSending(false);
    }
  }

  async function applyBuildFromNaturalCommand(
    baseSession: AiAssistantSession,
    optimisticSession: AiAssistantSession,
    ownerKey: string
  ) {
    const resolution = resolveNaturalApplyBuild(baseSession);
    const resolvedBuildId = resolution.status === 'READY' ? resolution.build.id : undefined;
    const appendResult = (text: string, warnings: string[] = []) => {
      const createdAt = new Date().toISOString();
      const assistantMessage: AiChatMessage = {
        id: createAiMessageId('draft-apply'),
        role: 'assistant',
        text,
        createdAt,
        kind: 'part',
        warnings
      };
      const nextSession = {
        ...optimisticSession,
        messages: [...optimisticSession.messages, assistantMessage],
        latestActiveBuildId: resolvedBuildId ?? optimisticSession.latestActiveBuildId,
        updatedAt: createdAt
      };
      setSession(nextSession);
      saveAssistantSession(nextSession, ownerKey);
      setRevealMessageId(assistantMessage.id);
    };

    if (resolution.status === 'MISSING') {
      appendResult('바로 앞 대화에 적용할 변경안이 없습니다. 먼저 원하는 변경안을 요청해 주세요.');
      return;
    }
    if (resolution.status === 'AMBIGUOUS') {
      appendResult('바로 앞 대화에 선택 가능한 조합이 여러 개입니다. 원하는 카드의 적용 버튼을 눌러 주세요.');
      return;
    }
    if (resolution.status === 'BLOCKED') {
      appendResult('호환성 검증을 통과하지 못한 변경안은 적용할 수 없습니다. 다른 변경안을 요청해 주세요.', ['DRAFT_APPLY_BLOCKED']);
      return;
    }
    if (resolution.status !== 'READY') return;

    const build = resolution.build;
    setIsSending(true);
    setApplyingBuildId(build.id);
    setApplyError(null);
    setFailedBuild(null);
    try {
      const appliedDraft = await applyAiBuildToQuoteDraft({
        buildId: build.id,
        conflictPolicy: 'REPLACE',
        items: build.items.map((item) => ({
          partId: item.partId,
          category: item.category,
          quantity: item.quantity
        }))
      }, crypto.randomUUID());
      saveSelectedAiBuild(build);
      queryClient.setQueryData(['quote-draft', 'current'], appliedDraft);
      void queryClient.invalidateQueries({ queryKey: ['quote-draft', 'current'] });
      void queryClient.invalidateQueries({ queryKey: ['parts', 'slot-candidates'] });
      startAiDraftApplicationFeedback({
        draft: appliedDraft,
        applicationKind: applicationKindForBuild(build),
        activeBuildId: build.id
      });
      if (!isEmbedded) {
        setOpen(false);
      }
      navigate('/self-quote');
    } catch {
      setFailedBuild(build);
      setApplyError('AI 조합을 셀프 견적 장바구니에 적용하지 못했습니다.');
      appendResult('변경안 자동 적용에 실패했습니다. 현재 견적은 변경되지 않았습니다. 카드의 적용 버튼으로 다시 시도해 주세요.', ['DRAFT_APPLY_FAILED']);
    } finally {
      setApplyingBuildId(null);
      setIsSending(false);
    }
  }

  const appendAssistantStatus = useCallback((text: string, warnings: string[] = []) => {
    const ownerKey = getAiStorageOwnerKey();
    if (!ownerKey) return;
    const baseSession = readAssistantSession(ownerKey);
    const createdAt = new Date().toISOString();
    const nextSession = {
      ...baseSession,
      messages: [...baseSession.messages, {
        id: createAiMessageId('draft-action'),
        role: 'assistant' as const,
        text,
        createdAt,
        kind: 'part' as const,
        warnings
      }],
      updatedAt: createdAt
    };
    setSession(nextSession);
    saveAssistantSession(nextSession, ownerKey);
  }, []);

  // 일반 칩은 기존처럼 자연어를 재전송한다. 다만 구체 RAM/SSD 상품 칩은 사용자가 이미 상품을
  // 골랐으므로 LLM/Tool 미리보기를 다시 태우지 않고 quote draft API로 바로 추가한다.
  const handleQuickReply = useCallback(async (
    reply: string,
    command?: AiQuickReplyCommand,
    messageId?: string,
    quickReplyKind?: AiQuickReplyKind
  ) => {
    if (!command) {
      setPendingSubmit({ text: reply, quickReplySource: quickReplyKind });
      return;
    }
    const commandId = `${messageId ?? 'quick-reply'}:${command.partId}`;
    if (runningQuickReplyCommandId) return;

    setRunningQuickReplyCommandId(commandId);
    try {
      // 캐시된 draft가 아니라 버튼을 누른 순간의 최신 수량을 읽어, 같은 RAM/SSD를 +1 한다.
      const currentDraft = await getCurrentQuoteDraft();
      const existingItem = currentDraft.items.find((item) => item.partId === command.partId);
      const nextQuantity = (existingItem?.quantity ?? 0) + command.quantityDelta;
      if (nextQuantity > 9) {
        appendAssistantStatus(`${command.partName}은(는) 최대 9개까지 담을 수 있습니다.`);
        return;
      }

      const updatedDraft = await putQuoteDraftItem(command.partId, nextQuantity);
      queryClient.setQueryData(['quote-draft', 'current'], updatedDraft);
      void queryClient.invalidateQueries({ queryKey: ['quote-draft', 'current'] });
      void queryClient.invalidateQueries({ queryKey: ['parts', 'slot-candidates'] });
      startAiDraftApplicationFeedback({
        draft: updatedDraft,
        applicationKind: 'PARTIAL_CHANGE',
        changeNote: `${command.partName} 추가됨 · 현재 수량 ${nextQuantity}개`
      });

      // 직접 선택한 다중 상품은 저장을 막지 않는다. 다만 이후 graph 검사에서 FAIL이면 채팅에도
      // 명확히 남겨 사용자가 견적 화면에서 조정할 수 있게 한다. 검사 실패 자체는 저장 실패가 아니다.
      void resolveBuildGraph({ source: 'QUOTE_DRAFT_CURRENT' })
        .then((graph) => {
          if (graph.toolResults.some((result) => result.status === 'FAIL')) {
            appendAssistantStatus(
              `${command.partName}은(는) 추가됐지만 현재 견적에 호환성 확인이 필요한 항목이 있습니다. 구매 전 견적 화면에서 조정해 주세요.`,
              ['DRAFT_COMPATIBILITY_WARNING']
            );
          }
        })
        .catch(() => {
          appendAssistantStatus(`${command.partName} 추가됨. 호환성 상태는 견적 화면에서 다시 확인해 주세요.`);
        });
    } catch {
      appendAssistantStatus(`${command.partName} 추가 실패. 현재 견적은 변경되지 않았습니다.`);
    } finally {
      setRunningQuickReplyCommandId(null);
    }
  }, [appendAssistantStatus, queryClient, runningQuickReplyCommandId]);

  // 새 메시지 추가로 리스트가 리렌더될 때 ChatMessage memo가 유지되도록 참조를 안정화한다.
  const selectBuild = useCallback(async (build: AiRecommendedBuild) => {
    if (applyingBuildId) return;
    const normalizedBuild = normalizeAiRecommendedBuild(build);
    setApplyError(null);
    setFailedBuild(null);
    setApplyingBuildId(normalizedBuild.id);
    try {
      const appliedDraft = await applyAiBuildToQuoteDraft({
        buildId: normalizedBuild.id,
        conflictPolicy: 'REPLACE',
        items: normalizedBuild.items.map((item) => ({
          partId: item.partId,
          category: item.category,
          quantity: item.quantity
        }))
      }, crypto.randomUUID());
      // 적용이 성공한 뒤에만 선택 빌드를 저장한다. 실패 시 /self-quote 패널이 미적용 빌드를 보여주는 불일치를 막는다.
      saveSelectedAiBuild(normalizedBuild);
      queryClient.setQueryData(['quote-draft', 'current'], appliedDraft);
      void queryClient.invalidateQueries({ queryKey: ['quote-draft', 'current'] });
      startAiDraftApplicationFeedback({
        draft: appliedDraft,
        applicationKind: applicationKindForBuild(normalizedBuild),
        activeBuildId: normalizedBuild.id
      });
      if (!isEmbedded) {
        setOpen(false);
      }
      navigate('/self-quote');
    } catch {
      setFailedBuild(normalizedBuild);
      setApplyError('AI 조합을 셀프 견적 장바구니에 적용하지 못했습니다.');
    } finally {
      setApplyingBuildId(null);
    }
  }, [applyingBuildId, queryClient, navigate]);

  useEffect(() => {
    if (!pendingAutoApplyBuild || isSending || applyingBuildId
      || autoApplyBuildRef.current === pendingAutoApplyBuild.id) return;
    const build = pendingAutoApplyBuild;
    autoApplyBuildRef.current = build.id;
    setPendingAutoApplyBuild(null);
    void selectBuild(build).finally(() => {
      if (autoApplyBuildRef.current === build.id) autoApplyBuildRef.current = null;
    });
  }, [applyingBuildId, isSending, pendingAutoApplyBuild, selectBuild]);

  async function startNewConversation() {
    if (isSending || isResettingConversation || applyingBuildId) return;

    const ownerKey = getAiStorageOwnerKey();
    if (!getToken() || !ownerKey) {
      setSubmitError(LOGIN_REQUIRED_MESSAGE);
      return;
    }

    setIsResettingConversation(true);
    setSubmitError(null);
    try {
      await resetBuildChatSession();
      await contextProgressQuery.refetch();
      const nextSession = resetAssistantConversation(ownerKey);
      setSession(nextSession);
      setPrompt('');
      setApplyError(null);
      setFailedBuild(null);
      setPendingAutoApplyBuild(null);
      setRevealMessageId(null);
      setPending(null);
      setPendingVisible(false);
      setCenterScrollbar((current) => ({ ...current, canScroll: false, visible: false, thumbTop: 0 }));
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        clearToken();
        setSession(readAssistantSession(null));
        setSubmitError(LOGIN_REQUIRED_MESSAGE);
        return;
      }
      setSubmitError('새 대화를 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.');
    } finally {
      setIsResettingConversation(false);
    }
  }

  const newConversationButton = (className: string) => (
    <button
      type="button"
      data-testid="ai-chat-new-conversation"
      onClick={() => void startNewConversation()}
      disabled={isSending || isResettingConversation || Boolean(applyingBuildId)}
      className={className}
    >
      <MessageSquarePlus size={16} />
      <span>{isResettingConversation ? '시작 중...' : '새 대화 시작하기'}</span>
    </button>
  );

  if (!isPanelOpen) {
    return (
      <button
        type="button"
        aria-label="AI 견적 챗봇 열기"
        data-testid="ai-chatbot-launcher"
        onClick={() => {
          setPlacement('side');
          setOpen(true);
        }}
        className="fixed bottom-5 right-5 z-50 flex h-14 w-14 items-center justify-center rounded-2xl bg-[#ce7237] text-white shadow-2xl transition-transform hover:-translate-y-0.5 focus:outline-none focus:ring-4 focus:ring-[#ce7237]/20"
      >
        <Bot size={26} />
      </button>
    );
  }

  const isCenteredAssistant = !isEmbedded && placement === 'center';
  if (isCenteredAssistant) {
    const centeredMessages = session.messages.filter((message) => message.id !== 'ai-intro');
    const hasMessages = centeredMessages.length > 0;
    const centeredPromptForm = (
      <form autoComplete="off" onSubmit={submitPrompt} className="mx-auto w-full max-w-[896px]">
        {submitError ? (
          <div role="alert" className="mb-3 rounded-xl bg-red-50 px-4 py-3 text-base font-bold text-red-700">
            {submitError}
          </div>
        ) : null}
        {applyError ? (
          <div role="alert" className="mb-3 flex flex-col gap-3 rounded-xl bg-red-50 px-4 py-3 text-base font-bold text-red-700 sm:flex-row sm:items-center sm:justify-between">
            <span>{applyError}</span>
            <button
              type="button"
              onClick={() => failedBuild && selectBuild(failedBuild)}
              disabled={!failedBuild || Boolean(applyingBuildId)}
              className="min-h-11 rounded bg-red-600 px-4 text-white disabled:bg-red-200"
            >
              재시도
            </button>
          </div>
        ) : null}
        <ContextUsageStatus
          progress={contextProgressQuery.data}
          isCompressing={isSending && contextProgressQuery.data?.phase === 'COMPRESSING'}
          size="large"
        />
        <label className="sr-only" htmlFor="ai-build-chat-input">AI에게 PC 견적 질문</label>
        <div className="flex min-h-[78px] items-center gap-3 rounded-full border border-slate-200 bg-white px-5 py-3 shadow-[0_22px_70px_rgba(15,23,42,0.14)] focus-within:border-slate-400 focus-within:ring-4 focus-within:ring-slate-100">
          <input
            id="ai-build-chat-input"
            aria-label="AI에게 PC 견적 질문"
            autoComplete="off"
            value={prompt}
            onChange={(event) => setPrompt(event.target.value)}
            disabled={isSending || isResettingConversation}
            placeholder="예산, 용도, 원하는 게임을 입력해 주세요"
            className="min-w-0 flex-1 bg-transparent px-3 text-[20px] font-medium leading-8 text-slate-900 outline-none placeholder:text-slate-400"
          />
          <button
            type="submit"
            aria-label="질문 보내기"
            disabled={!prompt.trim() || isSending || isResettingConversation}
            className="grid h-14 w-14 shrink-0 place-items-center rounded-full bg-commerce-ink text-white transition hover:bg-slate-700 disabled:bg-slate-300"
          >
            <Send size={24} />
          </button>
        </div>
      </form>
    );
    const centeredNewConversationButton = newConversationButton(
      'absolute left-0 -top-14 z-10 flex h-11 items-center gap-2 rounded-full bg-white px-4 text-sm font-black text-slate-700 shadow-lg transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-60 sm:-left-4 sm:top-0'
    );
    const centeredCloseButton = (
      <button
        type="button"
        data-testid="ai-chat-close-button"
        aria-label="상담봇 닫기"
        onClick={() => setOpen(false)}
        className="absolute right-0 -top-16 z-10 grid h-14 w-14 place-items-center rounded-full bg-white text-slate-600 shadow-lg transition hover:bg-slate-100 hover:text-commerce-ink focus:outline-none focus:ring-4 focus:ring-blue-100 sm:-right-16 sm:top-0"
      >
        <X size={25} />
      </button>
    );

    return (
      <section
        data-testid="ai-chatbot-modal"
        className="fixed inset-0 z-50 flex min-h-dvh bg-slate-950/60 px-4 py-6"
        role="dialog"
        aria-modal="true"
        aria-label="상담봇"
        onWheel={(event) => event.stopPropagation()}
        onTouchMove={(event) => event.stopPropagation()}
      >
        <div data-testid="ai-chatbot-panel" className="relative mx-auto flex h-[calc(100dvh-3rem)] w-full max-w-[1064px] scale-[0.8] flex-col">
          {hasMessages ? (
            <div className="flex h-full min-h-0 items-center justify-center">
              <div className="relative flex max-h-full min-h-0 w-full max-w-[896px] flex-col">
                {centeredNewConversationButton}
                {centeredCloseButton}
                <div className="relative min-h-0">
                  <div
                    ref={centerMessagesRef}
                    data-testid="ai-chat-messages"
                    className="scrollbar-hidden max-h-[calc(100dvh-14rem)] space-y-6 overflow-y-auto pb-4 pt-3"
                    onWheel={(event) => {
                      event.stopPropagation();
                      revealCenterScrollbar();
                    }}
                    onScroll={revealCenterScrollbar}
                    onTouchMove={(event) => {
                      event.stopPropagation();
                      revealCenterScrollbar();
                    }}
                  >
                    {centeredMessages.map((message, messageIndex) => (
                      <ChatMessage
                        key={message.id}
                        message={message}
                        onSelectBuild={selectBuild}
                        onQuickReply={handleQuickReply}
                        runningQuickReplyCommandId={runningQuickReplyCommandId}
                        applyingBuildId={applyingBuildId}
                        size="large"
                        reveal={message.id === revealMessageId}
                        precedingUserText={precedingUserTextFor(centeredMessages, messageIndex)}
                      />
                    ))}
                    {pending && pendingVisible ? (
                      <AiChatPendingBubble excerpt={pending.excerpt} size="large" />
                    ) : null}
                    <div ref={messagesEndRef} />
                  </div>

                  {stickToBottom.hasNewBelow ? (
                    <NewMessagesBelowButton onClick={() => stickToBottom.scrollToBottom(true)} />
                  ) : null}

                  {centerScrollbar.canScroll ? (
                    <div
                      aria-hidden="true"
                      data-testid="ai-chat-custom-scrollbar"
                      className="pointer-events-none absolute -right-7 w-[11px] rounded-full bg-white/10"
                      style={{
                        bottom: CENTER_SCROLLBAR_TRACK_BOTTOM,
                        opacity: centerScrollbar.visible ? 1 : 0,
                        top: CENTER_SCROLLBAR_TRACK_TOP,
                        transition: centerScrollbar.visible ? 'opacity 120ms ease-out' : 'opacity 700ms linear',
                        willChange: 'opacity'
                      }}
                    >
                      <div
                        data-testid="ai-chat-custom-scrollbar-thumb"
                        className="w-full rounded-full bg-white/70 shadow-[0_0_10px_rgba(255,255,255,0.18)]"
                        style={{
                          height: centerScrollbar.thumbHeight,
                          transform: `translateY(${centerScrollbar.thumbTop}px)`
                        }}
                      />
                    </div>
                  ) : null}
                </div>
                <div className="mt-3 shrink-0">
                  {centeredPromptForm}
                </div>
              </div>
            </div>
          ) : (
            <div className="flex h-full items-center justify-center px-0 py-12 text-center">
              <div className="relative mx-auto flex w-full max-w-[896px] -translate-y-3 flex-col items-center">
                {centeredNewConversationButton}
                {centeredCloseButton}
                <h2 className="text-[34px] font-black leading-[42px] text-white">
                  어떤 PC를 맞춰볼까요?
                </h2>
                <p className="mt-3 max-w-[728px] break-keep text-[20px] font-semibold leading-8 text-white/75">
                  예산, 주로 하는 게임이나 작업, 선호 브랜드를 편하게 입력해 주세요.
                </p>
                <div className="mt-7 w-full">
                  {centeredPromptForm}
                </div>
              </div>
            </div>
          )}
        </div>
      </section>
    );
  }

  const isDockedAssistant = !isEmbedded && isDesktopAssistant;
  const panelClassName = isEmbedded
    ? 'panel flex h-full min-h-0 flex-col overflow-hidden bg-[#f7f7f8]'
    : isDesktopAssistant
    ? 'ai-assistant-docked-panel fixed inset-y-0 right-0 z-50 flex h-dvh w-[390px] flex-col overflow-hidden bg-[#f7f7f8]'
    : 'fixed bottom-4 right-3 z-50 w-[min(calc(100vw-1.5rem),460px)] overflow-hidden rounded-2xl border border-slate-200 bg-[#f8fbff] shadow-2xl';
  const bodyClassName = `${isEmbedded || isDesktopAssistant ? 'min-h-0 flex-1' : 'max-h-[78vh]'} flex flex-col`;

  const panel = (
    <section
      data-testid="ai-chatbot-panel"
      className={panelClassName}
    >
      {!isDockedAssistant ? (
      <div className={isEmbedded ? 'border-b border-slate-200 bg-white px-4 py-3' : 'border-b border-[#c45c22] bg-[#de6c2d] px-4 py-3 text-white'}>
        <div className="flex items-center justify-between gap-3">
          <div className="flex min-w-0 items-center gap-3">
            {newConversationButton(isEmbedded
              ? 'flex shrink-0 items-center gap-1.5 rounded-md border border-slate-200 px-2.5 py-2 text-xs font-black text-slate-700 transition hover:bg-slate-50 disabled:cursor-not-allowed disabled:opacity-60'
              : 'flex shrink-0 items-center gap-1.5 rounded-md border border-white/30 px-2.5 py-2 text-xs font-black text-white transition hover:bg-white/10 disabled:cursor-not-allowed disabled:opacity-60')}
            <div className={isEmbedded ? 'grid h-10 w-10 shrink-0 place-items-center rounded-full bg-[#de6c2d] text-white shadow-sm' : 'grid h-9 w-9 shrink-0 place-items-center rounded-md bg-white text-[#de6c2d] shadow-sm'}>
              <Sparkles size={20} />
            </div>
            <div className="min-w-0">
              <h2 className={isEmbedded ? 'truncate text-sm font-black text-commerce-ink' : 'truncate text-sm font-black text-white'}>상담봇</h2>
              <p className={isEmbedded ? 'truncate text-xs font-bold text-slate-500' : 'truncate text-xs font-bold text-white/80'}>{surface === 'home' ? '내부 견적 자산 기준 · 호환성 자동 체크' : '현재 견적 기준 · 부품 교체 자동 적용'}</p>
            </div>
          </div>
          {!isEmbedded ? (
            <button
              type="button"
              aria-label="AI 견적 챗봇 닫기"
              onClick={() => setOpen(false)}
              className="grid h-9 w-9 place-items-center rounded-md border border-white/20 text-white transition hover:bg-white/10 focus:outline-none focus:ring-4 focus:ring-white/20"
            >
              <X size={17} />
            </button>
          ) : null}
        </div>
      </div>
      ) : null}

      <div className={`${bodyClassName} ${isDockedAssistant ? 'bg-[#f7f7f8]' : ''}`}>
        {isDockedAssistant ? (
          <div className="flex items-center justify-between px-4 pt-2">
            {newConversationButton('flex items-center gap-1.5 rounded-md px-2.5 py-2 text-xs font-black text-slate-600 transition hover:bg-slate-200 hover:text-slate-900 disabled:cursor-not-allowed disabled:opacity-60')}
            <button
              type="button"
              aria-label="AI 견적 챗봇 닫기"
              onClick={() => setOpen(false)}
              className="grid h-9 w-9 shrink-0 place-items-center rounded-md text-slate-500 transition hover:bg-slate-200 hover:text-slate-800 focus:outline-none focus:ring-4 focus:ring-orange-100"
            >
              <X size={17} />
            </button>
          </div>
        ) : null}
        <div className="relative flex min-h-0 flex-1 flex-col">
        <div ref={stickToBottom.containerRef} data-testid="ai-chat-messages" className="min-h-0 flex-1 space-y-3 overflow-y-auto px-4 py-4">
          {session.messages.map((message, messageIndex) => (
            <ChatMessage
              key={message.id}
              message={message}
              onSelectBuild={selectBuild}
              onQuickReply={handleQuickReply}
              runningQuickReplyCommandId={runningQuickReplyCommandId}
              applyingBuildId={applyingBuildId}
              reveal={message.id === revealMessageId}
              precedingUserText={precedingUserTextFor(session.messages, messageIndex)}
            />
          ))}
          {pending && pendingVisible ? (
            <AiChatPendingBubble excerpt={pending.excerpt} />
          ) : null}
          <div ref={messagesEndRef} />
        </div>
        {stickToBottom.hasNewBelow ? (
          <NewMessagesBelowButton onClick={() => stickToBottom.scrollToBottom(true)} />
        ) : null}
        </div>

        <form autoComplete="off" onSubmit={submitPrompt} className={isDockedAssistant || isEmbedded ? 'border-t border-slate-200 bg-[#f7f7f8] p-3' : 'border-t border-slate-200 bg-white p-3'}>
          {submitError ? (
            <div role="alert" className="mb-2 rounded-md border border-red-100 bg-red-50 px-3 py-2 text-xs font-bold text-red-700">
              {submitError}
            </div>
          ) : null}
          {applyError ? (
            <div role="alert" className="mb-2 flex flex-col gap-2 rounded-md border border-red-100 bg-red-50 px-3 py-2 text-xs font-bold text-red-700 sm:flex-row sm:items-center sm:justify-between">
              <span>{applyError}</span>
              <button
                type="button"
                onClick={() => failedBuild && selectBuild(failedBuild)}
                disabled={!failedBuild || Boolean(applyingBuildId)}
                className="min-h-8 rounded bg-red-600 px-3 text-white disabled:bg-red-200"
              >
                재시도
              </button>
            </div>
          ) : null}
          <ContextUsageStatus
            progress={contextProgressQuery.data}
            isCompressing={isSending && contextProgressQuery.data?.phase === 'COMPRESSING'}
          />
          <label className="sr-only" htmlFor="ai-build-chat-input">AI 챗봇에게 PC 사양 질문</label>
          <div className="flex gap-2 rounded-full border border-slate-200 bg-white p-1.5 shadow-inner focus-within:border-[#de6c2d] focus-within:ring-4 focus-within:ring-[#de6c2d]/15">
            <input
              id="ai-build-chat-input"
              aria-label="AI 챗봇에게 PC 사양 질문"
              autoComplete="off"
              value={prompt}
              onChange={(event) => setPrompt(event.target.value)}
              disabled={isSending || isResettingConversation}
              placeholder="PC 견적을 물어보세요..."
              className="min-w-0 flex-1 bg-transparent px-3 text-sm font-medium text-slate-900 outline-none placeholder:text-slate-400"
            />
            <button
              type="submit"
              aria-label="질문 보내기"
              disabled={!prompt.trim() || isSending || isResettingConversation}
              className="grid h-10 w-10 shrink-0 place-items-center rounded-full bg-[#de6c2d] text-white transition hover:bg-[#c45c22] disabled:bg-slate-300"
            >
              <Send size={17} />
            </button>
          </div>
        </form>
      </div>
    </section>
  );

  return panel;
}

function ContextUsageStatus({
  progress,
  isCompressing,
  size = 'default'
}: {
  progress?: AiChatContextProgress;
  isCompressing: boolean;
  size?: 'default' | 'large';
}) {
  const maxTokens = Math.max(1, progress?.maxTokens ?? 1500);
  const usedTokens = Math.max(0, progress?.usedTokens ?? 0);
  const remainingTokens = Math.max(0, progress?.remainingTokens ?? maxTokens - usedTokens);
  const usagePercent = Math.min(100, Math.round((usedTokens / maxTokens) * 100));
  const radius = 17;
  const circumference = 2 * Math.PI * radius;
  const dashOffset = circumference * (1 - usagePercent / 100);
  const circleSize = size === 'large' ? 'h-11 w-11' : 'h-9 w-9';

  return (
    <div className={`mb-2 flex min-h-9 items-center ${isCompressing ? 'justify-between' : 'justify-end'}`}>
      {isCompressing ? (
        <span className="text-xs font-medium text-slate-400" aria-live="polite">
          대화 맥락 압축 중
        </span>
      ) : null}
      <div
        className="group relative shrink-0"
        data-testid="ai-context-usage"
        aria-label={`대화 맥락 사용량 ${usedTokens} 토큰, 남은 양 ${remainingTokens} 토큰`}
      >
        <svg className={`${circleSize} -rotate-90`} viewBox="0 0 44 44" aria-hidden="true">
          <circle cx="22" cy="22" r={radius} fill="none" stroke="currentColor" strokeWidth="4" className="text-slate-200" />
          <circle
            cx="22"
            cy="22"
            r={radius}
            fill="none"
            stroke="currentColor"
            strokeWidth="4"
            strokeLinecap="round"
            strokeDasharray={circumference}
            strokeDashoffset={dashOffset}
            className="text-[#de6c2d] transition-[stroke-dashoffset] duration-300"
          />
        </svg>
        <span className="pointer-events-none absolute inset-0 grid place-items-center text-[9px] font-black text-slate-600">
          {usagePercent}%
        </span>
        <div
          role="tooltip"
          className="pointer-events-none absolute bottom-full right-0 z-30 mb-2 w-44 rounded-lg bg-slate-900 px-3 py-2 text-left text-xs text-white opacity-0 shadow-xl transition-opacity group-hover:opacity-100 group-focus-within:opacity-100"
        >
          <div className="font-bold">컨텍스트 사용량</div>
          <div className="mt-1 text-slate-200">사용량 {usedTokens.toLocaleString()} / {maxTokens.toLocaleString()} 토큰</div>
          <div className="text-slate-200">남은 양 {remainingTokens.toLocaleString()} 토큰</div>
        </div>
      </div>
    </div>
  );
}

function normalizeBoardFocus(value: AiBoardFocus | null | undefined): AiBoardFocus | null {
  if (!value || value.type !== 'PART_LOCATION') return null;
  const categories = value.categories.filter((category): category is PartCategory => category in PART_CATEGORY_LABELS);
  const uniqueCategories = [...new Set(categories)];
  if (uniqueCategories.length === 0) return null;
  return {
    type: 'PART_LOCATION',
    categories: uniqueCategories,
    label: value.label || `${uniqueCategories.map((category) => PART_CATEGORY_LABELS[category]).join(' · ')} 위치`
  };
}

// 홈에서도 서버가 현재 견적 문맥을 반드시 써야 하는 요청은 draft를 먼저 확보한다.
// 셀프견적 화면은 이 판정과 무관하게 항상 최신 draft를 보낸다.
function needsDraftContext(prompt: string) {
  const normalized = prompt.toLowerCase().replace(/\s+/g, '');
  const completionLike = /지금|현재|이견적|그래프|나머지|마저|채워|완성/.test(normalized);
  const simulationLike = /바꾸면|바꿨|교체하면|교체시|넣으면|달면|끼우면|끼면|박으면|올리면|올렸|내리면|내려|낮추면|늘리면|줄이면|갈아|넘어가면|업그레이드하면|다운그레이드하면|프레임|fps|성능|체감|비교/.test(normalized);
  // 변경 명령("그래픽카드 더 싼걸로", "램 빼줘")은 서버가 드래프트 기준 미리보기를 만들므로
  // 낡은 캐시본이 아닌 최신 드래프트를 실어 보낸다.
  const modifyLike = /바꿔|교체|싼|저렴|올려|빼|제거|삭제|넣어|담아|추가|수량|늘려|줄여/.test(normalized);
  return completionLike || simulationLike || modifyLike;
}

function messageKind(answerType: 'BUDGET' | 'PART' | 'GENERAL'): AiChatMessage['kind'] {
  if (answerType === 'BUDGET') return 'budget';
  if (answerType === 'PART') return 'part';
  return 'general';
}

function graphFocusFromResponse(
  response: {
    answerType: 'BUDGET' | 'PART' | 'GENERAL';
    warnings?: string[];
  },
  prompt: string
): BuildGraphFocus {
  if (response.answerType === 'BUDGET') {
    return {
      mode: 'BUILD_OVERVIEW',
      tool: toolFromPrompt(prompt)
    };
  }
  return {
    mode: response.warnings?.length || /왜|안돼|안 돼|호환|전력|파워|크기|장착/.test(prompt) ? 'ISSUE_PATH' : 'BUILD_OVERVIEW',
    tool: toolFromPrompt(prompt)
  };
}

function toolFromPrompt(prompt: string): BuildGraphFocus['tool'] {
  if (/파워|전력|w\b|W\b|psu/i.test(prompt)) return 'power';
  if (/케이스|크기|장착|길이|쿨러|높이/.test(prompt)) return 'size';
  if (/호환|소켓|메인보드|보드|ram|DDR/i.test(prompt)) return 'compatibility';
  if (/성능|게임|QHD|FPS|개발|AI|CUDA/i.test(prompt)) return 'performance';
  if (/가격|예산|만원|원/.test(prompt)) return 'price';
  return undefined;
}

// index번째 메시지 직전의 사용자 발화 — PC 상담 카드가 접수 증상으로 그대로 쓴다.
function precedingUserTextFor(messages: AiChatMessage[], index: number): string {
  for (let cursor = index - 1; cursor >= 0; cursor -= 1) {
    if (messages[cursor].role === 'user') return messages[cursor].text;
  }
  return '';
}

// 답변 텍스트를 문장 단위로 자른다. 문장부호 뒤 공백 또는 줄바꿈에서만 끊어 "3.5" 같은 소수점은 보존한다.
function splitIntoSentences(text: string): string[] {
  return text
    .split(/\n+/)
    .flatMap((line) => line.split(/(?<=[.!?…。])\s+/))
    .map((sentence) => sentence.trim())
    .filter(Boolean);
}

// API 원문은 세션·캐시 계약을 위해 그대로 보존하고, 화면에서만 읽기 좋은 문단으로 나눈다.
// 서버의 TOP3 응답처럼 한 줄에 이어진 번호 목록은 항목별로 분리하고, 긴 설명은 두 문장씩 묶는다.
function assistantMessageParagraphs(text: string): string[][] {
  const displayText = text
    .replace(/\r\n?/g, '\n')
    .replace(/[ \t]+(?=\d{1,2}[.)]\s)/g, '\n')
    .replace(/[ \t]+(?=담고 싶은 부품이 있으면)/g, '\n')
    .trim();
  const paragraphs: string[][] = [];

  displayText.split(/\n+/).map((line) => line.trim()).filter(Boolean).forEach((line) => {
    const sentences = splitIntoSentences(line);
    if (!sentences.length) return;
    if (/^\d{1,2}[.)]\s/.test(line) || sentences.length <= 2) {
      paragraphs.push(sentences);
      return;
    }
    for (let index = 0; index < sentences.length; index += 2) {
      paragraphs.push(sentences.slice(index, index + 2));
    }
  });

  return paragraphs.length ? paragraphs : [[text]];
}

// 새로 추가된 문장 하나를 자연스럽게 페이드 인한다. 커스텀 keyframe 없이 opacity 트랜지션만 쓴다(index.css 무수정).
function FadeInSentence({ text, leadingSpace }: { text: string; leadingSpace: boolean }) {
  const [shown, setShown] = useState(false);
  useEffect(() => {
    const id = window.requestAnimationFrame(() => setShown(true));
    return () => window.cancelAnimationFrame(id);
  }, []);
  return (
    <span
      data-testid="ai-message-sentence"
      className={`transition-opacity duration-300 ${shown ? 'opacity-100' : 'opacity-0'}`}
    >
      {leadingSpace ? ' ' : ''}{text}
    </span>
  );
}

// 카드 프레임이 부드럽게 등장(내용은 카드 내부에서 한 칸씩 채워짐 — CompactBuildCard 참고).
function FadeInBlock({ children }: { children: ReactNode }) {
  const [shown, setShown] = useState(false);
  useEffect(() => {
    // 초기 숨김 상태를 한 프레임 페인트한 뒤 표시해 트랜지션이 스냅 없이 재생되게 한다(이중 rAF).
    let raf2 = 0;
    const raf1 = window.requestAnimationFrame(() => {
      raf2 = window.requestAnimationFrame(() => setShown(true));
    });
    return () => {
      window.cancelAnimationFrame(raf1);
      window.cancelAnimationFrame(raf2);
    };
  }, []);
  return (
    <div className={`transition-all duration-300 ease-out ${shown ? 'opacity-100 translate-y-0' : 'opacity-0 translate-y-1'}`}>
      {children}
    </div>
  );
}

/**
 * 위로 올려 읽는 중 새 답변이 도착했을 때만 뜨는 복귀 버튼 — 자동 스크롤로 끌어내리는 대신
 * 사용자가 직접 내려갈 수단을 준다(읽던 위치 보존). 바닥에 닿으면 자동 추적이 다시 켜진다.
 */
function NewMessagesBelowButton({ onClick }: { onClick: () => void }) {
  return (
    <div className="pointer-events-none absolute inset-x-0 bottom-3 z-10 flex justify-center">
      <button
        type="button"
        data-testid="ai-chat-scroll-to-latest"
        onClick={onClick}
        className="pointer-events-auto inline-flex items-center gap-1.5 rounded-full border border-[#e2c3ad] bg-white px-3 py-1.5 text-[11px] font-black text-[#c45c22] shadow-lg transition hover:bg-[#fff4ec] focus:outline-none focus:ring-4 focus:ring-[#de6c2d]/20"
      >
        <ArrowDown size={13} />
        새 메시지
      </button>
    </div>
  );
}

// 카드 내부 섹션을 순서대로 하나씩 노출하기 위한 스텝 카운터(0→count). active가 아니면 즉시 전체 노출.
function useStepReveal(count: number, active: boolean, stepMs: number): number {
  const [shown, setShown] = useState(active ? 1 : count);
  useEffect(() => {
    if (!active) {
      setShown(count);
      return;
    }
    setShown(1);
    let cancelled = false;
    const timers: number[] = [];
    for (let index = 1; index < count; index += 1) {
      const nextShown = index + 1;
      timers.push(window.setTimeout(() => {
        if (!cancelled) setShown(nextShown);
      }, index * stepMs));
    }
    return () => {
      cancelled = true;
      timers.forEach((timer) => window.clearTimeout(timer));
    };
  }, [active, count, stepMs]);
  return active ? shown : count;
}

function prefersReducedMotion() {
  return typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

// 방금 도착한 답변을 문장 → 카드 순서로 한 스텝씩 노출한다. 문장은 길이에 비례한 간격, 카드는 고정 간격.
// active가 아니면(과거 메시지·모션 최소화·스텝 1개) 전체를 즉시 노출한다.
function useSequentialReveal(sentences: string[], extraCount: number, active: boolean): number {
  const total = sentences.length + extraCount;
  const [count, setCount] = useState(active ? 1 : total);

  useEffect(() => {
    if (!active) {
      setCount(total);
      return;
    }
    setCount(1);
    let cancelled = false;
    const timers: number[] = [];
    let elapsed = 0;
    for (let index = 1; index < total; index += 1) {
      const delay = index < sentences.length
        ? Math.min(240 + sentences[index].length * 16, 720) // 문장: 읽는 속도처럼
        : 850; // 카드: 내부 섹션이 차근차근 채워지는 걸 보여주도록 넉넉한 간격
      elapsed += delay;
      const nextCount = index + 1;
      timers.push(window.setTimeout(() => {
        if (!cancelled) setCount(nextCount);
      }, elapsed));
    }
    return () => {
      cancelled = true;
      timers.forEach((timer) => window.clearTimeout(timer));
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, total]);

  return active ? count : total;
}

function InlinePartRecommendationCards({
  recommendation,
  size
}: {
  recommendation: AiPartRecommendation;
  size: AiChatMessageSize;
}) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const isLarge = size === 'large';
  const [addingPartId, setAddingPartId] = useState<string | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const detailQueries = useQueries({
    queries: recommendation.options.map((option) => ({
      queryKey: ['parts', 'detail', option.partId],
      queryFn: () => getPart(option.partId),
      staleTime: 60_000
    }))
  });

  const addPart = async (part: PartRow) => {
    if (addingPartId) return;
    setAddingPartId(part.id);
    setFeedback(null);
    try {
      const updatedDraft = await putQuoteDraftItem(part.id, 1, crypto.randomUUID());
      queryClient.setQueryData(['quote-draft', 'current'], updatedDraft);
      void queryClient.invalidateQueries({ queryKey: ['parts', 'slot-candidates'] });
      setFeedback(`${part.name}을(를) 견적에 담았습니다.`);
    } catch {
      setFeedback('견적에 담지 못했습니다. 잠시 후 다시 시도해 주세요.');
    } finally {
      setAddingPartId(null);
    }
  };

  return (
    <section
      data-testid="ai-inline-part-recommendation"
      className={`${isLarge ? 'mt-4 rounded-[24px] p-4' : 'mt-2 rounded-2xl p-3'} border border-slate-200 bg-white shadow-sm`}
    >
      <div className="mb-3 flex items-center justify-between gap-3">
        <div>
          <p className={`${isLarge ? 'text-lg' : 'text-sm'} font-black text-slate-900`}>
            {PART_CATEGORY_LABELS[recommendation.category]} 추천
          </p>
          <p className={`${isLarge ? 'text-sm' : 'text-[11px]'} mt-0.5 text-slate-500`}>
            추천 부품을 비교하고 바로 견적에 담을 수 있어요.
          </p>
        </div>
        <span className="shrink-0 rounded-full bg-orange-50 px-2.5 py-1 text-[11px] font-black text-[#de6c2d]">
          {recommendation.options.length}개
        </span>
      </div>

      <div className="grid gap-2">
        {recommendation.options.map((option, index) => {
          const detail = detailQueries[index]?.data;
          const part: PartRow = detail?.id === option.partId
            ? detail
            : {
                id: option.partId,
                category: recommendation.category,
                name: option.name,
                price: option.price,
                status: 'ACTIVE'
              };
          const rows = detail?.id === option.partId ? specRows(part).slice(0, 3) : [];
          const isAdding = addingPartId === part.id;
          return (
            <article
              key={part.id}
              data-testid="ai-inline-part-card"
              className={`${isLarge ? 'gap-4 rounded-2xl p-4' : 'gap-3 rounded-xl p-3'} flex border border-slate-200 bg-slate-50/70`}
            >
              <button
                type="button"
                onClick={() => navigate(`/parts/${part.id}`)}
                aria-label={`${part.name} 상세 보기`}
                className={`${isLarge ? 'h-24 w-24' : 'h-20 w-20'} shrink-0 overflow-hidden rounded-xl border border-slate-200 bg-white`}
              >
                <img
                  src={partImageUrl(part)}
                  alt=""
                  className="h-full w-full object-contain p-2"
                  onError={(event) => handlePartImageError(event, part.category)}
                />
              </button>
              <div className="min-w-0 flex-1">
                {part.manufacturer ? (
                  <p className="mb-0.5 truncate text-[10px] font-bold text-slate-400">{part.manufacturer}</p>
                ) : null}
                <button
                  type="button"
                  onClick={() => navigate(`/parts/${part.id}`)}
                  className={`${isLarge ? 'text-base' : 'text-[13px]'} line-clamp-2 text-left font-black leading-5 text-slate-900 hover:text-[#de6c2d]`}
                >
                  {part.name}
                </button>
                {rows.length > 0 ? (
                  <p className={`${isLarge ? 'text-xs' : 'text-[10px]'} mt-1 line-clamp-2 text-slate-500`}>
                    {rows.map((row) => `${row.label} ${row.value}`).join(' · ')}
                  </p>
                ) : null}
                <div className="mt-2 flex flex-wrap items-center justify-between gap-2">
                  <strong className={`${isLarge ? 'text-lg' : 'text-sm'} text-[#de6c2d]`}>
                    {part.price.toLocaleString('ko-KR')}원
                  </strong>
                  <button
                    type="button"
                    disabled={Boolean(addingPartId)}
                    onClick={() => void addPart(part)}
                    className="rounded-lg bg-slate-900 px-3 py-1.5 text-[11px] font-black text-white transition hover:bg-[#de6c2d] disabled:cursor-wait disabled:opacity-50"
                  >
                    {isAdding ? '담는 중...' : '견적에 담기'}
                  </button>
                </div>
              </div>
            </article>
          );
        })}
      </div>
      {feedback ? <p className="mt-2 text-xs font-bold text-slate-600" role="status">{feedback}</p> : null}
    </section>
  );
}
const ChatMessage = memo(function ChatMessage({
  message,
  onSelectBuild,
  onQuickReply,
  runningQuickReplyCommandId,
  applyingBuildId,
  size = 'default',
  reveal = false,
  precedingUserText = ''
}: {
  message: AiChatMessage;
  onSelectBuild: (build: AiRecommendedBuild) => void;
  onQuickReply: (
    reply: string,
    command?: AiQuickReplyCommand,
    messageId?: string,
    quickReplyKind?: AiQuickReplyKind
  ) => void;
  runningQuickReplyCommandId: string | null;
  applyingBuildId: string | null;
  size?: AiChatMessageSize;
  reveal?: boolean;
  /** 이 assistant 답변을 만든 직전 사용자 메시지 — PC 상담 카드의 접수 증상으로 쓴다. */
  precedingUserText?: string;
}) {
  const isUser = message.role === 'user';
  const isLarge = size === 'large';
  const messageSurfaceClassName = isUser
    ? `${isLarge ? 'rounded-[22px] px-5 py-4 text-[20px] leading-8 bg-brand-blue' : 'rounded-2xl bg-[#de6c2d] px-3 py-2 text-sm leading-6'} text-white shadow-sm`
    : `${isLarge ? 'px-1 py-2 text-[20px] leading-8 text-white' : 'px-1 py-1 text-sm leading-6 text-slate-700'}`;
  const assistantLabelClassName = isLarge
    ? 'mb-2 gap-3 text-[15px] text-white/85'
    : 'mb-1 gap-2 text-[11px] text-[#de6c2d]';
  const assistantIconClassName = isLarge
    ? 'h-7 w-7 bg-white/10 text-white'
    : 'h-5 w-5 bg-[#de6c2d] text-white';

  // 리빌 타임라인: 문장들 → 카드(가이드/시뮬/평가/견적) 순서로 한 스텝씩 노출한다.
  const textParagraphs = useMemo(
    () => (isUser ? [] : assistantMessageParagraphs(message.text)),
    [isUser, message.text]
  );
  const sentences = useMemo(() => textParagraphs.flat(), [textParagraphs]);
  const extraCount = isUser
    ? 0
    : (message.supportGuidance ? 1 : 0)
      + (message.simulation ? 1 : 0)
      + (message.buildAssessment ? 1 : 0)
      + (message.partRecommendation ? 1 : 0)
      + (message.builds?.length ?? 0);
  const animate = reveal && !isUser && !prefersReducedMotion() && sentences.length + extraCount > 1;
  const revealedCount = useSequentialReveal(sentences, extraCount, animate);
  const sentencesShown = animate ? Math.min(revealedCount, sentences.length) : sentences.length;
  const extrasShown = animate ? Math.max(0, revealedCount - sentences.length) : extraCount;
  const textDone = !animate || sentencesShown >= sentences.length;
  // 카드들을 DOM 순서대로 순회하며 현재 노출 스텝까지만 보이게 한다.
  let extraCursor = 0;
  const revealNextExtra = () => {
    const visible = !animate || extrasShown > extraCursor;
    extraCursor += 1;
    return visible;
  };
  let paragraphSentenceCursor = 0;

  return (
    <div className={`flex ${isUser ? 'justify-end' : 'justify-start'}`}>
      <div className={`max-w-full ${isUser ? 'w-fit max-w-[86%]' : 'w-full'}`}>
        <div
          data-testid={isUser ? 'ai-chat-message-user' : 'ai-chat-message-assistant'}
          data-message-surface={isUser ? 'bubble' : 'plain'}
          className={messageSurfaceClassName}
        >
          {!isUser ? (
            <div className={`${assistantLabelClassName} flex items-center font-black`}>
              <span className={`${assistantIconClassName} ai-message-author-icon grid place-items-center rounded-full`}>
                <Sparkles size={isLarge ? 17 : 12} />
              </span>
              {message.supportGuidance ? 'PC 상태 안내' : message.buildAssessment ? '견적 점수 설명' : message.simulation ? '성능 시뮬레이션' : '상담봇'}
            </div>
          ) : null}
          {isUser ? (
            <p className="break-keep">{message.text}</p>
          ) : (
            <div
              data-testid="ai-message-text"
              className={`${isLarge ? 'space-y-3' : 'space-y-2'} break-keep`}
              aria-live={animate ? 'polite' : undefined}
            >
              {textParagraphs.map((paragraph, paragraphIndex) => {
                const paragraphStart = paragraphSentenceCursor;
                paragraphSentenceCursor += paragraph.length;
                const visibleSentenceCount = animate
                  ? Math.max(0, Math.min(paragraph.length, sentencesShown - paragraphStart))
                  : paragraph.length;
                if (visibleSentenceCount === 0) return null;
                return (
                  <p key={`${paragraphIndex}:${paragraph[0]}`} data-testid="ai-message-paragraph">
                    {animate
                      ? paragraph.slice(0, visibleSentenceCount).map((sentence, index) => (
                        <FadeInSentence key={index} text={sentence} leadingSpace={index > 0} />
                      ))
                      : paragraph.join(' ')}
                  </p>
                );
              })}
            </div>
          )}
          {!isUser && message.quickReplies?.length && textDone ? (
            <div data-testid="ai-quick-replies" className={`${isLarge ? 'mt-3 gap-3' : 'mt-2 gap-2'} flex flex-wrap`}>
              {message.quickReplies.map((reply) => {
                const command = message.quickReplyCommands?.find((item) => item.label === reply);
                const commandId = command ? `${message.id}:${command.partId}` : null;
                const isRunning = commandId !== null && runningQuickReplyCommandId === commandId;
                return (
                  <button
                    key={reply}
                    type="button"
                    disabled={isRunning}
                    onClick={() => onQuickReply(reply, command, message.id, message.quickReplyKind)}
                    className={`${isLarge ? 'px-4 py-2 text-[15px]' : 'px-3 py-1.5 text-[11px]'} rounded-full border border-slate-200 bg-white font-black text-slate-600 shadow-sm transition hover:border-[#de6c2d] hover:text-[#de6c2d] focus:outline-none focus:ring-4 focus:ring-[#de6c2d]/15 disabled:cursor-wait disabled:opacity-60`}
                  >
                    {isRunning ? '추가 중...' : reply}
                  </button>
                );
              })}
            </div>
          ) : null}
        </div>

        {message.supportGuidance && revealNextExtra() ? (
          animate
            ? <FadeInBlock><SupportGuidanceCard guidance={message.supportGuidance} size={size} symptom={precedingUserText} /></FadeInBlock>
            : <SupportGuidanceCard guidance={message.supportGuidance} size={size} symptom={precedingUserText} />
        ) : null}

        {message.simulation && revealNextExtra() ? (
          animate
            ? <FadeInBlock><SimulationResultCard simulation={message.simulation} size={size} /></FadeInBlock>
            : <SimulationResultCard simulation={message.simulation} size={size} />
        ) : null}

        {message.buildAssessment && revealNextExtra() ? (
          animate
            ? <FadeInBlock><BuildAssessmentCard assessment={message.buildAssessment} size={size} /></FadeInBlock>
            : <BuildAssessmentCard assessment={message.buildAssessment} size={size} />
        ) : null}

        {message.partRecommendation && revealNextExtra() ? (
          animate
            ? <FadeInBlock><InlinePartRecommendationCards recommendation={message.partRecommendation} size={size} /></FadeInBlock>
            : <InlinePartRecommendationCards recommendation={message.partRecommendation} size={size} />
        ) : null}

        {message.builds?.length ? (
          <div className={`${isLarge ? 'mt-4 gap-3' : 'mt-2 gap-2'} grid`}>
            {message.builds.map((build) => {
              if (!revealNextExtra()) return null;
              const key = `${message.id}-${build.id}`;
              const distinction = deriveBuildDistinction(build, message.builds ?? []);
              return animate
                ? <FadeInBlock key={key}><CompactBuildCard build={build} messageId={message.id} onSelectBuild={onSelectBuild} applyingBuildId={applyingBuildId} size={size} reveal distinction={distinction} /></FadeInBlock>
                : <CompactBuildCard key={key} build={build} messageId={message.id} onSelectBuild={onSelectBuild} applyingBuildId={applyingBuildId} size={size} distinction={distinction} />;
            })}
          </div>
        ) : null}
      </div>
    </div>
  );
}, (prev, next) => (
  // 세션 저장→syncSession이 메시지 객체를 매번 새로 만들기 때문에 참조 비교로는 memo가 무효다.
  // 일반 메시지는 id당 내용이 불변이지만 적용 완료 메시지는 같은 id에서 분석 중→최종 수치로 갱신된다.
  // 따라서 id와 text를 함께 비교하고, 나머지 카드 상태는 기존 콜백/로딩 비교를 유지한다.
  // applyingBuildId가 바뀌면 카드 버튼의 로딩/비활성 상태가 갱신되도록 비교에 포함한다.
  prev.message.id === next.message.id
  && prev.message.text === next.message.text
  && prev.onSelectBuild === next.onSelectBuild
  && prev.onQuickReply === next.onQuickReply
  && prev.runningQuickReplyCommandId === next.runningQuickReplyCommandId
  && prev.applyingBuildId === next.applyingBuildId
  && prev.size === next.size
  && prev.reveal === next.reveal
  && prev.precedingUserText === next.precedingUserText
));

function SupportGuidanceCard({
  guidance,
  size = 'default',
  symptom = ''
}: {
  guidance: AiSupportGuidance;
  size?: AiChatMessageSize;
  /** 이 안내를 만든 사용자 증상 문장 — [PC Agent로 바로 접수]가 그대로 전달한다. */
  symptom?: string;
}) {
  const navigate = useNavigate();
  const isLarge = size === 'large';
  const possibleCauses = guidance.possibleCauses ?? [];
  const [downloadState, setDownloadState] = useState<'idle' | 'downloading' | 'done' | 'error'>('idle');
  const [downloadMessage, setDownloadMessage] = useState('');
  const [diagnosisState, setDiagnosisState] = useState<'idle' | 'requesting' | 'accepted' | 'rejected' | 'error'>('idle');
  const [diagnosisMessage, setDiagnosisMessage] = useState('');
  const [diagnosisMode, setDiagnosisMode] = useState<'LIVE' | 'DEMO'>('LIVE');
  const diagnosisRequestInFlight = useRef(false);
  const diagnosisConnectionController = useRef<AbortController | null>(null);
  const canDownload = guidance.actions.some((action) => action.type === 'DOWNLOAD_PC_AGENT');
  const supportRoute = guidance.actions.find((action) => action.type === 'OPEN_SUPPORT_NEW')?.route ?? '/support/new';

  useEffect(() => () => diagnosisConnectionController.current?.abort(), []);

  async function requestAgentDiagnosis() {
    if (diagnosisRequestInFlight.current) return;
    diagnosisRequestInFlight.current = true;
    setDiagnosisState('requesting');
    setDiagnosisMessage('');
    const controller = new AbortController();
    diagnosisConnectionController.current = controller;
    try {
      const connected = await ensurePcAgentConnected(controller.signal, (phase) => {
        if (!controller.signal.aborted) {
          setDiagnosisMessage(pcAgentConnectionMessage(phase));
        }
      });
      if (!connected) {
        setDiagnosisState('error');
        setDiagnosisMessage('PC Agent 연결 시간이 초과됐습니다. 실행 상태를 확인한 뒤 다시 시도해 주세요.');
        return;
      }
      const response = await requestPcAgentDiagnosis({
        symptom: symptom.trim(),
        requestedChecks: ['cpu', 'gpu', 'memory', 'disk', 'cooling'],
        mode: diagnosisMode
      }, controller.signal);
      if (response.status === 'ACCEPTED') {
        setDiagnosisState('accepted');
        setDiagnosisMessage('설치된 PC Agent가 증상을 접수했습니다. PC 화면의 진단 창을 확인해 주세요.');
        const destination = new URL(supportRoute, window.location.origin);
        destination.searchParams.set('diagnosisId', response.diagnosisId);
        navigate(`${destination.pathname}${destination.search}`);
      } else {
        setDiagnosisState('rejected');
        setDiagnosisMessage(response.message || `PC Agent가 요청을 처리하지 않았습니다. (${response.status})`);
      }
    } catch (cause) {
      if (controller.signal.aborted) return;
      setDiagnosisState('error');
      if (cause instanceof ApiError && cause.code === 'AGENT_DISCONNECTED') {
        setDiagnosisMessage('실행 중인 PC Agent가 없습니다. 아래에서 다운로드해 실행한 뒤 다시 접수해 주세요.');
      } else if (cause instanceof ApiError && cause.status === 401) {
        setDiagnosisMessage('로그인 후 PC Agent 접수를 이용해 주세요.');
      } else {
        setDiagnosisMessage('PC Agent 접수 요청에 실패했습니다. 잠시 후 다시 시도해 주세요.');
      }
    } finally {
      if (diagnosisConnectionController.current === controller) {
        diagnosisConnectionController.current = null;
      }
      diagnosisRequestInFlight.current = false;
    }
  }

  async function downloadAgent() {
    if (downloadState === 'downloading') return;
    setDownloadState('downloading');
    setDownloadMessage('');
    try {
      await downloadPcAgentForCurrentUser();
      setDownloadState('done');
      setDownloadMessage('PCAgent.zip을 내려받았습니다. 압축을 풀고 PCAgent.exe를 실행해 주세요.');
    } catch (error) {
      setDownloadState('error');
      setDownloadMessage(error instanceof ApiError && error.status === 401
        ? '로그인 후 PC Agent를 다운로드해 주세요.'
        : 'PC Agent를 내려받지 못했습니다. 잠시 후 다시 시도해 주세요.');
    }
  }

  return (
    <section
      data-testid="ai-support-guidance"
      data-response-surface="plain"
      className={`${isLarge ? 'mt-4 px-1 py-2' : 'mt-2 px-1 py-2'}`}
      aria-label={guidance.title}
    >
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0">
          <div className="flex items-center gap-2">
            <LifeBuoy size={isLarge ? 20 : 16} className="shrink-0 text-cyan-700" />
            <h3 className={`${isLarge ? 'text-lg text-white' : 'text-sm text-commerce-ink'} font-black`}>{guidance.title}</h3>
          </div>
          <p className={`${isLarge ? 'mt-2 text-base leading-7 text-white/80' : 'mt-1 text-xs leading-5 text-slate-600'} break-keep font-semibold`}>
            {guidance.summary}
          </p>
        </div>
        <span className="shrink-0 rounded-full border border-cyan-200 bg-white px-2 py-1 text-[10px] font-black text-cyan-700">
          진단 전 안내
        </span>
      </div>

      {possibleCauses.length ? (
        <div className={`${isLarge ? 'mt-4 p-4' : 'mt-3 p-3'} rounded-md border border-amber-200 bg-amber-50`}>
          <p className={`${isLarge ? 'text-sm' : 'text-xs'} font-black text-amber-800`}>증상만으로 예상되는 원인</p>
          <ul className={`${isLarge ? 'mt-2 gap-2 text-sm' : 'mt-1.5 gap-1.5 text-xs'} grid text-amber-900`}>
            {possibleCauses.map((cause) => (
              <li key={cause} className="flex items-start gap-2">
                <span aria-hidden="true" className="mt-[7px] h-1.5 w-1.5 shrink-0 rounded-full bg-amber-500" />
                <span className="break-keep font-bold">{cause}</span>
              </li>
            ))}
          </ul>
        </div>
      ) : null}

      <ul className={`${isLarge ? 'mt-4 gap-2 text-sm text-white/85' : 'mt-3 gap-1.5 text-xs text-slate-700'} grid`}>
        {guidance.beforeDiagnosisChecks.map((check) => (
          <li key={check} className="flex items-start gap-2">
            <CheckCircle2 size={isLarge ? 17 : 14} className="mt-0.5 shrink-0 text-cyan-700" />
            <span className="break-keep font-bold">{check}</span>
          </li>
        ))}
      </ul>

      <p className={`${isLarge ? 'mt-4 text-sm leading-6' : 'mt-3 text-[11px] leading-5'} rounded-md border border-cyan-100 bg-white px-3 py-2 font-semibold text-slate-600`}>
        위 항목은 입력한 증상에서 흔히 확인하는 가능성입니다. 원인 확정과 지원 방식은 PC Agent의 별도 진단 AI가 동의한 로그를 확인한 뒤 안내합니다.
      </p>

      {symptom.trim() ? (
        <div className={`${isLarge ? 'mt-4' : 'mt-3'} flex items-center gap-3`}>
          <button
            type="button"
            role="switch"
            aria-label="시연 모드"
            aria-checked={diagnosisMode === 'DEMO'}
            data-testid="ai-agent-demo-mode"
            disabled={diagnosisState === 'requesting' || diagnosisState === 'accepted'}
            onClick={() => setDiagnosisMode((current) => current === 'LIVE' ? 'DEMO' : 'LIVE')}
            className={`${diagnosisMode === 'DEMO' ? 'bg-cyan-700' : 'bg-slate-300'} relative h-6 w-11 rounded-full transition focus:outline-none focus:ring-4 focus:ring-cyan-100 disabled:cursor-not-allowed disabled:opacity-60`}
          >
            <span
              aria-hidden="true"
              className={`${diagnosisMode === 'DEMO' ? 'translate-x-5' : 'translate-x-1'} absolute left-0 top-1 h-4 w-4 rounded-full bg-white shadow transition`}
            />
          </button>
          <div>
            <p className={`${isLarge ? 'text-sm' : 'text-xs'} font-black text-slate-700`}>
              {diagnosisMode === 'DEMO' ? 'Code 43 시연 모드' : '실시간 측정'}
            </p>
            <p className={`${isLarge ? 'text-xs' : 'text-[10px]'} font-semibold text-slate-500`}>
              {diagnosisMode === 'DEMO'
                ? '다음 진단 한 건에만 시연 모드를 요청합니다.'
                : '실제 PC 센서와 그래픽 장치 상태를 진단합니다.'}
            </p>
          </div>
        </div>
      ) : null}

      <div className={`${isLarge ? 'mt-4 gap-3' : 'mt-3 gap-2'} flex flex-wrap`}>
        {symptom.trim() ? (
          <button
            type="button"
            data-testid="ai-agent-diagnosis-request"
            disabled={diagnosisState === 'requesting' || diagnosisState === 'accepted'}
            onClick={requestAgentDiagnosis}
            className={`${isLarge ? 'px-4 py-2.5 text-sm' : 'px-3 py-2 text-xs'} inline-flex items-center gap-2 rounded-md bg-cyan-700 font-black text-white transition hover:bg-cyan-800 focus:outline-none focus:ring-4 focus:ring-cyan-100 disabled:cursor-not-allowed disabled:opacity-60`}
          >
            <LifeBuoy size={isLarge ? 18 : 15} />
            {diagnosisState === 'requesting' ? '접수 중...' : diagnosisState === 'accepted' ? '접수 완료' : 'PC Agent로 바로 접수'}
          </button>
        ) : null}
        {canDownload ? (
          <button
            type="button"
            data-testid="ai-download-pc-agent"
            disabled={downloadState === 'downloading'}
            onClick={downloadAgent}
            className={`${isLarge ? 'px-4 py-2.5 text-sm' : 'px-3 py-2 text-xs'} inline-flex items-center gap-2 rounded-md bg-brand-blue font-black text-white transition hover:bg-blue-700 focus:outline-none focus:ring-4 focus:ring-blue-100 disabled:cursor-wait disabled:opacity-60`}
          >
            <Download size={isLarge ? 18 : 15} />
            {downloadState === 'downloading' ? '준비 중...' : 'PC Agent 다운로드'}
          </button>
        ) : null}
        <button
          type="button"
          data-testid="ai-open-support-new"
          onClick={() => navigate(supportRoute)}
          className={`${isLarge ? 'px-4 py-2.5 text-sm' : 'px-3 py-2 text-xs'} inline-flex items-center gap-2 rounded-md border border-slate-300 bg-white font-black text-slate-700 transition hover:border-brand-blue hover:text-brand-blue focus:outline-none focus:ring-4 focus:ring-blue-100`}
        >
          <LifeBuoy size={isLarge ? 18 : 15} />
          AS 접수 화면 보기
        </button>
      </div>

      {diagnosisMessage ? (
        <p
          aria-live="polite"
          data-testid="ai-agent-diagnosis-status"
          className={`${isLarge ? 'mt-3 text-sm' : 'mt-2 text-[11px]'} font-bold ${diagnosisState === 'accepted' ? 'text-emerald-700' : diagnosisState === 'error' || diagnosisState === 'rejected' ? 'text-red-600' : 'text-cyan-700'}`}
        >
          {diagnosisMessage}
        </p>
      ) : null}

      {downloadMessage ? (
        <p
          aria-live="polite"
          className={`${isLarge ? 'mt-3 text-sm' : 'mt-2 text-[11px]'} font-bold ${downloadState === 'error' ? 'text-red-600' : 'text-emerald-700'}`}
        >
          {downloadMessage}
        </p>
      ) : null}

      <p className={`${isLarge ? 'mt-4 text-xs text-white/60' : 'mt-3 text-[10px] text-slate-500'} break-keep`}>{guidance.disclaimer}</p>
    </section>
  );
}

function pcAgentConnectionMessage(phase: PcAgentConnectionPhase) {
  return {
    'approval-required': '브라우저에서 PCAgent 열기를 승인해 주세요.',
    launching: 'PC Agent를 실행하고 있습니다.',
    waiting: 'PC Agent 연결을 기다리고 있습니다.',
    connected: 'PC Agent 연결이 완료됐습니다.',
    'timed-out': 'PC Agent 연결 시간이 초과됐습니다.'
  }[phase];
}

function BuildAssessmentCard({ assessment, size = 'default' }: { assessment: AiBuildAssessment; size?: AiChatMessageSize }) {
  const isLarge = size === 'large';
  return (
    <section
      data-testid="ai-build-assessment"
      data-response-surface="plain"
      className={`${isLarge ? 'mt-4 px-1 py-2' : 'mt-2 px-1 py-2'}`}
      aria-label={`현재 견적 종합 점수 ${assessment.score}점 / ${assessment.maxScore}점`}
    >
      <div className="flex flex-wrap items-end justify-between gap-2">
        <div>
          <p className={`${isLarge ? 'text-base text-blue-200' : 'text-xs text-brand-blue'} font-black`}>현재 견적 종합 점수</p>
          <p className={`${isLarge ? 'text-4xl text-white' : 'text-2xl text-commerce-ink'} mt-1 font-black`}>
            {assessment.score}<span className={`${isLarge ? 'text-base text-white/60' : 'text-xs text-slate-400'} ml-1`}>/ {assessment.maxScore}</span>
          </p>
        </div>
        <span className="rounded-full border border-blue-200 bg-white px-2 py-1 text-[11px] font-black text-brand-blue">
          {assessment.grade} · {assessment.label}
        </span>
      </div>
      <p className={`${isLarge ? 'text-base leading-7 text-white/85' : 'text-xs leading-5 text-slate-700'} mt-3 break-keep font-bold`}>
        {assessment.summary}
      </p>
      {assessment.strengths.length ? <AssessmentList title="강점" items={assessment.strengths} tone="positive" size={size} /> : null}
      {assessment.cautions.length ? <AssessmentList title="주의점" items={assessment.cautions} tone="caution" size={size} /> : null}
      {assessment.recommendations.length ? (
        <div className={`${isLarge ? 'border-white/20' : 'border-blue-100'} mt-3 border-t pt-3`}>
          <p className={`${isLarge ? 'text-white/70' : 'text-slate-500'} text-[11px] font-black`}>개선 우선순위</p>
          <ol className="mt-1.5 space-y-1.5">
            {assessment.recommendations.map((item) => (
              <li key={`${item.priority}-${item.category}`} className="flex gap-2 rounded bg-white px-2.5 py-2 text-xs leading-5 text-slate-700">
                <span className="grid h-5 w-5 shrink-0 place-items-center rounded-full bg-brand-blue text-[10px] font-black text-white">{item.priority}</span>
                <span><strong>{item.title}</strong><br /><span className="text-slate-500">{item.reason}</span></span>
              </li>
            ))}
          </ol>
        </div>
      ) : null}
    </section>
  );
}

function AssessmentList({ title, items, tone, size = 'default' }: {
  title: string;
  items: AiBuildAssessment['strengths'];
  tone: 'positive' | 'caution';
  size?: AiChatMessageSize;
}) {
  const isLarge = size === 'large';
  return (
    <div className="mt-3">
      <p className={`${isLarge ? 'text-white/70' : 'text-slate-500'} text-[11px] font-black`}>{title}</p>
      <ul className="mt-1.5 space-y-1.5">
        {items.map((item) => (
          <li
            key={item.code}
            className={`rounded border px-2.5 py-2 text-xs leading-5 ${
              tone === 'positive'
                ? 'border-emerald-100 bg-emerald-50 text-emerald-800'
                : item.severity === 'FAIL'
                  ? 'border-red-100 bg-red-50 text-red-800'
                  : 'border-amber-100 bg-amber-50 text-amber-800'
            }`}
          >
            <strong>{item.title}</strong><br />{item.description}
          </li>
        ))}
      </ul>
    </div>
  );
}

function SimulationResultCard({ simulation, size = 'default' }: { simulation: AiPerformanceSimulation; size?: AiChatMessageSize }) {
  const isLarge = size === 'large';
  const fpsRows = simulation.fpsComparisons ?? [];
  const specRows = simulation.specComparisons ?? [];
  const score = simulation.scoreComparison;
  const maxFps = Math.max(
    1,
    ...fpsRows.flatMap((row) => [row.currentFps ?? 0, row.targetFps ?? 0])
  );

  return (
    <section
      data-testid="ai-simulation-result"
      data-response-surface="plain"
      className={`${isLarge ? 'mt-4 px-1 py-2' : 'mt-2 px-1 py-2'}`}
    >
      <div className={`${isLarge ? 'gap-3' : 'gap-2'} flex flex-wrap items-start justify-between`}>
        <div className="min-w-0">
          <div className={`${isLarge ? 'gap-3 text-base text-blue-200' : 'gap-2 text-xs text-brand-blue'} flex items-center font-black`}>
            <BarChart3 size={isLarge ? 20 : 14} />
            성능 시뮬레이션
          </div>
          <div className={`${isLarge ? 'mt-2 text-[20px] leading-8 text-white' : 'mt-1 text-sm text-commerce-ink'} break-keep font-black`}>
            {simulation.currentPart.name} → {simulation.targetPart.name}
          </div>
        </div>
        <span className={`${isLarge ? 'px-3 py-1.5 text-[15px]' : 'px-2 py-1 text-[11px]'} rounded bg-white font-black text-slate-600`}>
          {PART_CATEGORY_LABELS[simulation.category]}
        </span>
      </div>

      {score ? (
        <div className={`${isLarge ? 'mt-4 rounded-lg p-4' : 'mt-3 rounded-md p-3'} bg-white`}>
          <div className={`${isLarge ? 'gap-3 text-base' : 'gap-2 text-xs'} flex items-center justify-between`}>
            <span className="font-black text-slate-700">{score.label}</span>
            <span className={`font-black ${score.delta && score.delta > 0 ? 'text-commerce-green' : score.delta && score.delta < 0 ? 'text-commerce-sale' : 'text-slate-500'}`}>
              {formatSigned(score.delta, '점')}
            </span>
          </div>
          <div className={`${isLarge ? 'mt-3 gap-3' : 'mt-2 gap-2'} grid`}>
            <ComparisonBar label="현재" value={score.currentScore} max={100} tone="slate" size={size} />
            <ComparisonBar label="변경 후" value={score.targetScore} max={100} tone="blue" size={size} />
          </div>
        </div>
      ) : null}

      {fpsRows.length ? (
        <div className={`${isLarge ? 'mt-4 rounded-lg' : 'mt-3 rounded-md'} overflow-hidden border border-blue-100 bg-white`}>
          <div className={`${isLarge ? 'gap-3 px-4 py-3 text-[15px]' : 'gap-2 px-3 py-2 text-[11px]'} grid grid-cols-[1.2fr_0.8fr_1.2fr] border-b border-blue-50 font-black text-slate-500`}>
            <span>게임/해상도</span>
            <span className="text-right">FPS 변화</span>
            <span>비교 막대</span>
          </div>
          <div className="divide-y divide-blue-50">
            {fpsRows.map((row) => (
              <div key={`${row.gameTitle}-${row.resolution}-${row.graphicsPreset ?? ''}`} className={`${isLarge ? 'gap-3 px-4 py-3 text-base' : 'gap-2 px-3 py-2 text-xs'} grid grid-cols-[1.2fr_0.8fr_1.2fr]`}>
                <div className="min-w-0">
                  <div className="break-keep font-black text-commerce-ink">{row.gameTitle}</div>
                  <div className={`${isLarge ? 'mt-1 text-[15px]' : 'mt-0.5 text-[11px]'} font-bold text-slate-500`}>{row.resolution}{row.graphicsPreset ? ` · ${row.graphicsPreset}` : ''}</div>
                </div>
                <div className="text-right font-black text-slate-700">
                  <div>{formatFps(row.currentFps)} → {formatFps(row.targetFps)}</div>
                  <div className={`${row.deltaFps && row.deltaFps > 0 ? 'text-commerce-green' : row.deltaFps && row.deltaFps < 0 ? 'text-commerce-sale' : 'text-slate-400'}`}>
                    {formatSigned(row.deltaFps, 'fps')}
                  </div>
                </div>
                <div className="grid content-center gap-1">
                  <MiniBar value={row.currentFps} max={maxFps} className="bg-slate-300" size={size} />
                  <MiniBar value={row.targetFps} max={maxFps} className="bg-brand-blue" size={size} />
                </div>
              </div>
            ))}
          </div>
        </div>
      ) : null}

      {specRows.length ? (
        <div className={`${isLarge ? 'mt-4 gap-3' : 'mt-3 gap-2'} grid sm:grid-cols-2`}>
          {specRows.map((row) => (
            <div key={row.label} className={`${isLarge ? 'rounded-lg p-3 text-base' : 'rounded-md p-2 text-xs'} border border-blue-100 bg-white`}>
              <div className="font-black text-commerce-ink">{row.label}</div>
              <div className="mt-1 flex items-center justify-between gap-2 text-slate-600">
                <span className="truncate">{row.currentValue ?? '-'}</span>
                <span className="font-black text-slate-400">→</span>
                <span className="truncate font-black text-brand-blue">{row.targetValue ?? '-'}</span>
              </div>
              {row.deltaText ? <div className={`${isLarge ? 'mt-2 text-[15px]' : 'mt-1 text-[11px]'} font-bold text-commerce-green`}>{row.deltaText}</div> : null}
            </div>
          ))}
        </div>
      ) : null}

      {simulation.warnings?.length ? (
        <div className={`${isLarge ? 'mt-4 rounded-lg px-4 py-3 text-base leading-7' : 'mt-3 rounded-md px-3 py-2 text-xs leading-5'} bg-amber-50 font-bold text-amber-700`}>
          {simulation.warnings[0]}
        </div>
      ) : null}
      <p className={`${isLarge ? 'mt-4 text-[15px] leading-7 text-white/65' : 'mt-3 text-[11px] leading-5 text-slate-500'} break-keep font-bold`}>
        {simulation.disclaimer
          ?? '본 수치는 내부 벤치마크 DB 기준 참고용 추정치입니다. 실제 성능은 게임 버전, 그래픽 옵션, 드라이버, 해상도, 냉각·전원 환경에 따라 달라질 수 있습니다.'}
      </p>
    </section>
  );
}

function ComparisonBar({ label, value, max, tone, size = 'default' }: { label: string; value?: number | null; max: number; tone: 'slate' | 'blue'; size?: AiChatMessageSize }) {
  const isLarge = size === 'large';
  return (
    <div className={`${isLarge ? 'grid-cols-[68px_1fr_62px] gap-3 text-[15px]' : 'grid-cols-[48px_1fr_44px] gap-2 text-[11px]'} grid items-center font-bold text-slate-500`}>
      <span>{label}</span>
      <MiniBar value={value} max={max} className={tone === 'blue' ? 'bg-brand-blue' : 'bg-slate-300'} size={size} />
      <span className="text-right text-commerce-ink">{formatPlainNumber(value)}</span>
    </div>
  );
}

function MiniBar({ value, max, className, size = 'default' }: { value?: number | null; max: number; className: string; size?: AiChatMessageSize }) {
  const width = Math.max(4, Math.min(100, Math.round(((value ?? 0) / Math.max(1, max)) * 100)));
  return (
    <div className={`${size === 'large' ? 'h-3' : 'h-2'} overflow-hidden rounded-full bg-slate-100`}>
      <div className={`h-full rounded-full ${className}`} style={{ width: `${width}%` }} />
    </div>
  );
}

// 변경 미리보기 → 성능 패널 비교 연동을 이미 보낸 (메시지, 빌드) 쌍 — 채팅을 다시 열어 과거 카드가
// 재마운트될 때 옛 비교가 다시 켜지지 않도록 메시지 단위로 1회만 발행한다.
// 키에 messageId가 들어가야 같은 시연을 반복할 때(서버 캐시로 같은 build.id가 다시 와도)
// 새 응답 메시지에서는 비교가 다시 켜진다 — build.id 단독 키는 두 번째 시연부터 비교를 영구 억제했다.
const perfCompareNotifiedKeys = new Set<string>();

// 특이점에서 비교할 핵심 부품(성능 체감이 큰 순서)과, 짧은 설명에 쓸 한국어 명칭.
const DISTINCTION_CATEGORY_ORDER: PartCategory[] = ['GPU', 'CPU', 'RAM', 'STORAGE'];
const EMPHASIS_WORD: Partial<Record<PartCategory, string>> = {
  GPU: '그래픽',
  CPU: 'CPU',
  RAM: '메모리',
  STORAGE: '저장'
};

// 같은 응답의 다른 추천들과 비교해 이 조합만의 특이점을 "짧은 설명"으로 만든다(부품명 X — 잘리면 의미 없음).
// 카테고리별 지출을 다른 조합 평균과 비교해 이 조합이 가장 힘준/줄인 부분 + 가격 위치를 한 구절로 표현한다.
// 백엔드 summary가 모든 카드에 동일한 보일러플레이트라 프런트에서 실제 차이를 뽑아 대체한다.
function deriveBuildDistinction(build: AiRecommendedBuild, builds: AiRecommendedBuild[]): string | null {
  if (!builds || builds.length < 2) return null;
  const others = builds.filter((candidate) => candidate.id !== build.id);
  const prices = builds.map((candidate) => candidate.totalPrice);
  const minPrice = Math.min(...prices);
  const maxPrice = Math.max(...prices);
  const isCheapest = build.totalPrice === minPrice && minPrice !== maxPrice;
  const isPriciest = build.totalPrice === maxPrice && minPrice !== maxPrice;

  const spendOf = (target: AiRecommendedBuild, category: PartCategory) => target.items
    .filter((item) => item.category === category)
    .reduce((sum, item) => sum + item.price * (item.quantity || 1), 0);

  // 다른 조합 평균 대비 지출 차이가 가장 큰 카테고리 = 이 조합의 힘준/줄인 지점.
  let emphasisCategory: PartCategory | null = null;
  let emphasisDelta = 0;
  for (const category of DISTINCTION_CATEGORY_ORDER) {
    const mine = spendOf(build, category);
    const avgOthers = others.reduce((sum, candidate) => sum + spendOf(candidate, category), 0) / others.length;
    const delta = mine - avgOthers;
    if (Math.abs(delta) > Math.abs(emphasisDelta) && Math.abs(delta) >= 30000) {
      emphasisDelta = delta;
      emphasisCategory = category;
    }
  }
  const word = emphasisCategory ? EMPHASIS_WORD[emphasisCategory] : null;

  if (isPriciest) return word && emphasisDelta > 0 ? `${word} 비중을 높인 고사양` : '성능을 우선한 구성';
  if (isCheapest) return word && emphasisDelta < 0 ? `${word} 비중을 낮춘 가성비` : '가격을 아낀 구성';
  return '성능·가격 균형';
}

function CompactBuildCard({
  build,
  messageId,
  onSelectBuild,
  applyingBuildId,
  size = 'default',
  reveal = false,
  distinction
}: {
  build: AiRecommendedBuild;
  messageId: string;
  onSelectBuild: (build: AiRecommendedBuild) => void;
  applyingBuildId: string | null;
  size?: AiChatMessageSize;
  reveal?: boolean;
  distinction?: string | null;
}) {
  // 변경 미리보기 카드는 전체 견적이 아니라 바뀐 부품만 보여준다(전체 8부품 나열은 무엇이 바뀌는지 흐린다).
  // 적용은 여전히 build 전체(items 전량)로 하므로 나머지 부품이 삭제되지 않는다.
  const isEditPreview = build.label === '변경 미리보기' && build.appliedPartCategories.length > 0;
  const changedItems = build.items.filter((item) => build.appliedPartCategories.includes(item.category));
  const isVerifiedAutoApply = isVerifiedAutoApplyBuild(build);
  const changeReceipt = build.displayChangeReceipt;
  const receiptChanges = changeReceipt?.changes ?? changedItems.map((item) => ({
    category: item.category,
    beforeLabel: '이전 구성',
    afterLabel: item.name
  }));
  const totalDelta = changeReceipt
    ? changeReceipt.afterTotalPrice - changeReceipt.beforeTotalPrice
    : null;

  // CPU/GPU 변경 미리보기가 그려지면 셀프견적 성능 패널의 교체 비교도 함께 켠다(이벤트 발행만 — 디자인 불변).
  useEffect(() => {
    const notifiedKey = `${messageId}:${build.id}`;
    if (!isEditPreview || perfCompareNotifiedKeys.has(notifiedKey)) return;
    const changed = changedItems.find((item) => (item.category === 'CPU' || item.category === 'GPU') && item.partId);
    if (!changed) return;
    perfCompareNotifiedKeys.add(notifiedKey);
    requestPerfCompare({
      category: changed.category as 'CPU' | 'GPU',
      partId: changed.partId,
      name: changed.name,
      price: changed.price,
      origin: 'AI',
      requestKey: notifiedKey,
      totalPriceComparison: changeReceipt ? {
        before: changeReceipt.beforeTotalPrice,
        after: changeReceipt.afterTotalPrice
      } : undefined,
      // 연계 변경(예: 새 GPU에 필요한 파워)도 함께 실어야 종합점수 고스트가
      // "기존 파워+새 GPU"라는 실제로는 제안되지 않은 조합을 0점으로 그리지 않는다.
      linkedChanges: changedItems
        .filter((item) => item !== changed && item.partId)
        .map((item) => ({ category: item.category, partId: item.partId, name: item.name, price: item.price }))
    });
  }, [messageId, build.id, isEditPreview, changedItems, changeReceipt]);
  const primaryItems = isEditPreview && changedItems.length > 0 ? changedItems : build.items.slice(0, 5);
  const isLarge = size === 'large';
  // 이 카드가 적용 중이면 로딩 표시, 다른 카드가 적용 중이면 클릭이 조용히 무시되지 않도록 함께 비활성화한다.
  const isApplyingThis = applyingBuildId === build.id;
  const isApplyDisabled = Boolean(applyingBuildId);

  // 카드 내부를 헤더 → 제목·특이사항·가격 → 담기 버튼 순서로 하나씩 채운다(강조).
  const animateSections = reveal && !prefersReducedMotion();
  let sectionIndex = 0;
  const headerIdx = sectionIndex++;
  const titleIdx = sectionIndex++;
  const buttonIdx = sectionIndex++;
  const visibleSections = useStepReveal(sectionIndex, animateSections, 280);
  const sectionStyle = (idx: number): CSSProperties | undefined => (animateSections
    ? {
      opacity: idx < visibleSections ? 1 : 0,
      transform: idx < visibleSections ? 'translateY(0)' : 'translateY(6px)',
      transition: 'opacity 300ms ease-out, transform 300ms ease-out, color 150ms ease, background-color 150ms ease, border-color 150ms ease'
    }
    : undefined);

  return (
    <article data-testid="ai-build-card" className={`${isLarge ? 'rounded-[22px] p-5' : 'rounded-2xl p-3'} border border-slate-200 bg-white shadow-sm`}>
      <div style={sectionStyle(headerIdx)} className={`${isLarge ? 'gap-3' : 'gap-2'} flex flex-wrap items-center`}>
        <span className={`${isLarge ? 'px-3 py-1.5 text-[15px]' : 'px-2.5 py-1 text-[11px]'} rounded-full bg-brand-blue font-black text-white`}>
          {isVerifiedAutoApply ? '자동 변경' : build.label}
        </span>
        {build.appliedPartCategories.map((category) => (
          <span key={category} className={`${isLarge ? 'px-3 py-1.5 text-[15px]' : 'px-2.5 py-1 text-[11px]'} rounded-full bg-emerald-50 font-black text-emerald-700`}>
            {PART_CATEGORY_LABELS[category]} {isVerifiedAutoApply ? '교체' : '반영됨'}
          </span>
        ))}
      </div>
      {isVerifiedAutoApply ? (
        <div data-testid="ai-auto-applied-change" style={sectionStyle(titleIdx)} className={isLarge ? 'mt-4' : 'mt-3'}>
          <h3 className={`${isLarge ? 'text-[20px] leading-8' : 'text-sm leading-5'} font-black text-commerce-ink`}>변경 전후</h3>
          <div className={`${isLarge ? 'mt-3 gap-3' : 'mt-2 gap-2'} grid`}>
            {receiptChanges.map((change) => (
              <div key={change.category} className={`${isLarge ? 'p-4' : 'p-3'} rounded-lg bg-slate-50`}>
                <div className={`${isLarge ? 'text-sm' : 'text-[11px]'} mb-2 font-black text-slate-500`}>{PART_CATEGORY_LABELS[change.category]}</div>
                <div className="grid grid-cols-[minmax(0,1fr)_auto_minmax(0,1fr)] items-center gap-2">
                  <span data-testid="ai-change-before" className={`${isLarge ? 'text-base leading-7' : 'text-xs leading-5'} min-w-0 break-words font-bold text-slate-500`}>{change.beforeLabel}</span>
                  <ArrowRight size={isLarge ? 20 : 16} className="shrink-0 text-slate-400" aria-hidden="true" />
                  <span data-testid="ai-change-after" className={`${isLarge ? 'text-base leading-7' : 'text-xs leading-5'} min-w-0 break-words font-black text-commerce-ink`}>{change.afterLabel}</span>
                </div>
              </div>
            ))}
            {changeReceipt ? (
              <div className={`${isLarge ? 'p-4' : 'p-3'} rounded-lg border border-blue-100 bg-blue-50/60`}>
                <div className={`${isLarge ? 'text-sm' : 'text-[11px]'} mb-2 font-black text-slate-500`}>예상가</div>
                <div className="flex flex-wrap items-center gap-2">
                  <span data-testid="ai-price-before" className={`${isLarge ? 'text-base' : 'text-xs'} font-bold text-slate-500 line-through`}>{changeReceipt.beforeTotalPrice.toLocaleString()}원</span>
                  <ArrowRight size={isLarge ? 20 : 16} className="text-slate-400" aria-hidden="true" />
                  <span data-testid="ai-price-after" className={`${isLarge ? 'text-lg' : 'text-sm'} font-black text-brand-blue`}>{changeReceipt.afterTotalPrice.toLocaleString()}원</span>
                  {totalDelta !== null ? (
                    <span className={`${isLarge ? 'text-sm' : 'text-[11px]'} font-black ${totalDelta <= 0 ? 'text-emerald-700' : 'text-amber-700'}`}>
                      ({totalDelta > 0 ? '+' : ''}{totalDelta.toLocaleString()}원)
                    </span>
                  ) : null}
                </div>
              </div>
            ) : null}
          </div>
        </div>
      ) : (
        <div style={sectionStyle(titleIdx)} className={`${isLarge ? 'mt-4 gap-3' : 'mt-3 gap-2'} flex flex-col sm:flex-row sm:items-start sm:justify-between`}>
          <div className="min-w-0">
            <h3 className={`${isLarge ? 'text-[20px] leading-8' : 'text-sm leading-5'} font-black text-commerce-ink`}>{build.title}</h3>
            <p className={`${isLarge ? 'mt-2 text-base leading-7' : 'mt-1 text-xs leading-5'} line-clamp-2 break-keep ${distinction ? 'font-bold text-slate-600' : 'text-slate-500'}`}>{distinction || build.summary}</p>
          </div>
          <div className="shrink-0 text-left sm:text-right">
            <div className={`${isLarge ? 'text-[22px] leading-8' : 'text-base'} font-black text-brand-blue`}>{build.totalPrice.toLocaleString()}원</div>
            <div className={`${isLarge ? 'text-[15px]' : 'text-[11px]'} font-bold text-slate-500`}>
              {isEditPreview ? `변경 ${primaryItems.length}건` : `${build.items.length}개 부품`}
            </div>
          </div>
        </div>
      )}
      {isVerifiedAutoApply ? (
        <div
          data-testid="ai-auto-apply-status"
          style={sectionStyle(buttonIdx)}
          className={`${isLarge ? 'mt-4 min-h-14 gap-3 px-4 text-base' : 'mt-3 min-h-10 gap-2 px-3 text-xs'} flex w-full items-center justify-center rounded-lg bg-emerald-50 font-black text-emerald-700`}
        >
          <CheckCircle2 size={isLarge ? 21 : 15} />
          {isApplyingThis ? '검증된 변경을 자동 반영 중...' : '전체 검증 통과 · 자동 반영'}
        </div>
      ) : (
        <button
          type="button"
          onClick={() => onSelectBuild(build)}
          disabled={isApplyDisabled}
          style={sectionStyle(buttonIdx)}
          className={`${isLarge ? 'mt-4 min-h-14 gap-3 px-4 text-base' : 'mt-3 min-h-10 gap-2 px-3 text-xs'} flex w-full items-center justify-center rounded-full border border-blue-200 bg-white font-black text-brand-blue transition hover:border-brand-blue hover:bg-blue-50 focus:outline-none focus:ring-4 focus:ring-blue-100 disabled:border-slate-200 disabled:bg-slate-50 disabled:text-slate-400`}
        >
          <ShoppingCart size={isLarge ? 21 : 15} />
          {isApplyingThis ? '셀프 견적에 적용 중...' : '이 조합으로 셀프 견적 보기'}
        </button>
      )}
    </article>
  );
}

function formatPlainNumber(value?: number | null) {
  if (value === null || value === undefined) return '-';
  return Math.abs(value - Math.round(value)) < 0.05 ? String(Math.round(value)) : value.toFixed(1);
}

function formatFps(value?: number | null) {
  return value === null || value === undefined ? '-' : `${formatPlainNumber(value)}fps`;
}

function formatSigned(value?: number | null, unit = '') {
  if (value === null || value === undefined) return '-';
  const prefix = value > 0 ? '+' : '';
  return `${prefix}${formatPlainNumber(value)}${unit}`;
}
