import { useCallback, useEffect, useRef, useState } from 'react'
import type { DragEvent, FormEvent } from 'react'
import { ApiError } from './api'
import {
  addIssueComment,
  addIssueTag,
  createIssue,
  fetchBoardIssues,
  fetchBoards,
  fetchIssue,
  fetchMyIssues,
  fetchProjectUsers,
  fetchYtMe,
  fetchYtTags,
  removeIssueTag,
  searchIssues,
  updateIssue,
} from './youtrack'
import { pickInitialBoardId } from './youtrackBoard'
import type { YtBoard, YtColumn, YtIssue, YtIssueUpdate, YtTag, YtUser } from './youtrack'
import './youtrack.css'

function boardStorageKey(login: string): string {
  return `whisperrig.youtrack.board.${login}`
}

function loadStoredBoard(login: string): string | null {
  try {
    return window.localStorage.getItem(boardStorageKey(login))
  } catch {
    return null
  }
}

function storeBoard(login: string, boardId: string): void {
  try {
    window.localStorage.setItem(boardStorageKey(login), boardId)
  } catch {
    // localStorage может быть недоступен в приватном режиме.
  }
}

type Mode = 'board' | 'my' | 'search'

type IssueForm = {
  summary: string
  description: string
  state: string
  assignee_id: string
}

type CreateForm = {
  project_id: string
  summary: string
  description: string
  state: string
  assignee_id: string
}

const POLL_INTERVAL_MS = 12000
const COLUMN_PREVIEW_LIMIT = 6

function tasksLabel(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) {
    return `${count} задача`
  }
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 10 || mod100 >= 20)) {
    return `${count} задачи`
  }
  return `${count} задач`
}

function formFromIssue(issue: YtIssue): IssueForm {
  return {
    summary: issue.summary,
    description: issue.description ?? '',
    state: issue.state,
    assignee_id: issue.assignee?.id ?? '',
  }
}

function formatTimestamp(value: number | null | undefined): string {
  if (value === null || value === undefined) {
    return ''
  }
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? '' : date.toLocaleString('ru-RU')
}

function stateClass(state: string): string {
  const value = state.toLowerCase()
  if (value.includes('выполнено')) {
    return 'yt-badge yt-badge--ok'
  }
  if (
    value.includes('разработка') ||
    value.includes('ревью') ||
    value.includes('тестирование') ||
    value.includes('проверк') ||
    value.includes('мерж')
  ) {
    return 'yt-badge yt-badge--cyan'
  }
  if (value.includes('очередь')) {
    return 'yt-badge yt-badge--warn'
  }
  return 'yt-badge'
}

export function YouTrackPage({
  onUnauthorized,
  initialIssueId,
}: {
  onUnauthorized: () => void
  initialIssueId?: string
}) {
  const [boards, setBoards] = useState<YtBoard[]>([])
  const [boardId, setBoardId] = useState('')
  const [board, setBoard] = useState<YtBoard | null>(null)
  const [issues, setIssues] = useState<YtIssue[]>([])
  const [detailTeamUsers, setDetailTeamUsers] = useState<YtUser[]>([])
  const [detailTeamLoading, setDetailTeamLoading] = useState(false)
  const [createTeamUsers, setCreateTeamUsers] = useState<YtUser[]>([])
  const [createTeamLoading, setCreateTeamLoading] = useState(false)
  const [ytMe, setYtMe] = useState<YtUser | null>(null)
  const [mode, setMode] = useState<Mode>('board')
  const [myIssues, setMyIssues] = useState<YtIssue[]>([])
  const [searchInput, setSearchInput] = useState('')
  const [searchQuery, setSearchQuery] = useState('')
  const [searchResults, setSearchResults] = useState<YtIssue[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [actionError, setActionError] = useState('')
  const [busy, setBusy] = useState(false)

  const [selectedId, setSelectedId] = useState(initialIssueId ?? '')
  const [detail, setDetail] = useState<YtIssue | null>(null)
  const [detailLoading, setDetailLoading] = useState(false)
  const [detailError, setDetailError] = useState('')
  const [form, setForm] = useState<IssueForm>({
    summary: '',
    description: '',
    state: '',
    assignee_id: '',
  })
  const [commentText, setCommentText] = useState('')
  const [allTags, setAllTags] = useState<YtTag[]>([])
  const [tagsLoading, setTagsLoading] = useState(false)
  const [tagsError, setTagsError] = useState('')
  const [tagToAdd, setTagToAdd] = useState('')

  const [createOpen, setCreateOpen] = useState(false)
  const [createForm, setCreateForm] = useState<CreateForm>({
    project_id: '',
    summary: '',
    description: '',
    state: '',
    assignee_id: '',
  })
  const [createError, setCreateError] = useState('')

  const [draggingId, setDraggingId] = useState('')
  const [dropColumn, setDropColumn] = useState('')
  const [expandedColumns, setExpandedColumns] = useState<Set<string>>(() => new Set())

  const dirtyRef = useRef(false)
  const taskPanelRef = useRef<HTMLElement>(null)
  const taskCloseRef = useRef<HTMLButtonElement>(null)
  const createDialogRef = useRef<HTMLDivElement>(null)
  const createTriggerRef = useRef<HTMLButtonElement>(null)
  const lastFocusRef = useRef<HTMLElement | null>(null)
  const boardRequest = useRef(0)
  const myRequest = useRef(0)
  const searchRequest = useRef(0)
  const detailRequest = useRef(0)

  const fail = useCallback(
    (err: unknown, fallback: string, setter: (message: string) => void) => {
      if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
        return
      }
      setter(err instanceof Error ? err.message : fallback)
    },
    [onUnauthorized],
  )

  const loadTags = useCallback(async () => {
    setTagsLoading(true)
    try {
      const data = await fetchYtTags()
      setAllTags(data)
      setTagsError('')
    } catch (err) {
      fail(err, 'Не удалось загрузить теги YouTrack', setTagsError)
    } finally {
      setTagsLoading(false)
    }
  }, [fail])

  const closeDetail = useCallback(() => {
    detailRequest.current += 1
    dirtyRef.current = false
    setSelectedId('')
    setDetail(null)
    setDetailError('')
    setDetailLoading(false)
    setCommentText('')
    setTagToAdd('')
    setActionError('')
    const target = lastFocusRef.current
    lastFocusRef.current = null
    if (target && document.contains(target)) {
      window.requestAnimationFrame(() => target.focus())
    }
  }, [])

  const closeCreate = useCallback(() => {
    setCreateOpen(false)
    setCreateError('')
    const trigger = createTriggerRef.current
    if (trigger && document.contains(trigger)) {
      window.requestAnimationFrame(() => trigger.focus())
    }
  }, [])

  const loadBoard = useCallback(
    async (id: string, silent = false) => {
      if (!id) {
        return
      }
      const seq = ++boardRequest.current
      if (!silent) {
        setLoading(true)
      }
      try {
        const data = await fetchBoardIssues(id)
        if (seq !== boardRequest.current) {
          return
        }
        setBoard(data.board)
        setIssues(data.issues)
        setError('')
      } catch (err) {
        if (seq === boardRequest.current) {
          fail(err, 'Не удалось загрузить задачи доски', setError)
        }
      } finally {
        if (!silent && seq === boardRequest.current) {
          setLoading(false)
        }
      }
    },
    [fail],
  )

  const loadMy = useCallback(
    async (silent = false) => {
      const seq = ++myRequest.current
      if (!silent) {
        setLoading(true)
      }
      try {
        const list = await fetchMyIssues()
        if (seq !== myRequest.current) {
          return
        }
        setMyIssues(list)
        setError('')
      } catch (err) {
        if (seq === myRequest.current) {
          fail(err, 'Не удалось загрузить мои задачи', setError)
        }
      } finally {
        if (!silent && seq === myRequest.current) {
          setLoading(false)
        }
      }
    },
    [fail],
  )

  const loadSearch = useCallback(
    async (query: string, silent = false) => {
      const seq = ++searchRequest.current
      if (!silent) {
        setLoading(true)
      }
      try {
        const list = await searchIssues(query)
        if (seq !== searchRequest.current) {
          return
        }
        setSearchResults(list)
        setError('')
      } catch (err) {
        if (seq === searchRequest.current) {
          fail(err, 'Не удалось выполнить поиск', setError)
        }
      } finally {
        if (!silent && seq === searchRequest.current) {
          setLoading(false)
        }
      }
    },
    [fail],
  )

  const loadDetail = useCallback(
    async (id: string, silent = false) => {
      if (!id) {
        return
      }
      const seq = ++detailRequest.current
      if (!silent) {
        setDetailLoading(true)
      }
      try {
        const issue = await fetchIssue(id)
        if (seq !== detailRequest.current) {
          return
        }
        setDetail(issue)
        setDetailError('')
        if (!dirtyRef.current) {
          setForm(formFromIssue(issue))
        }
      } catch (err) {
        if (seq === detailRequest.current) {
          fail(err, 'Не удалось загрузить задачу', setDetailError)
        }
      } finally {
        if (!silent && seq === detailRequest.current) {
          setDetailLoading(false)
        }
      }
    },
    [fail],
  )

  const loadInitial = useCallback(async () => {
    try {
      const [boardsData, meData] = await Promise.all([fetchBoards(), fetchYtMe()])
      setBoards(boardsData)
      setYtMe(meData)
      const stored = loadStoredBoard(meData.login)
      let initial = pickInitialBoardId(boardsData, stored, meData.login)
      if (!stored && boardsData[0] && initial === boardsData[0].id) {
        // Первый вход: ищем первую непустую доску среди первых пяти, чтобы не открывать пустую.
        for (const candidate of boardsData.slice(0, 5)) {
          try {
            const data = await fetchBoardIssues(candidate.id)
            if (data.issues.length > 0) {
              initial = candidate.id
              break
            }
          } catch {
            break
          }
        }
      }
      setBoardId((current) => current || initial)
      setError('')
    } catch (err) {
      fail(err, 'Не удалось загрузить доски YouTrack', setError)
    } finally {
      setLoading(false)
    }
  }, [fail])

  useEffect(() => {
    // Начальная загрузка досок и текущей учётной записи YouTrack.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadInitial()
  }, [loadInitial])

  useEffect(() => {
    if (ytMe?.login && boardId) {
      storeBoard(ytMe.login, boardId)
    }
  }, [ytMe?.login, boardId])

  useEffect(() => {
    if (mode !== 'board' || !boardId) {
      return
    }
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadBoard(boardId)
  }, [mode, boardId, loadBoard])

  useEffect(() => {
    if (mode !== 'my') {
      return
    }
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadMy()
  }, [mode, loadMy])

  useEffect(() => {
    if (mode !== 'search' || !searchQuery) {
      return
    }
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadSearch(searchQuery)
  }, [mode, searchQuery, loadSearch])

  useEffect(() => {
    if (!selectedId) {
      return
    }
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadDetail(selectedId)
  }, [selectedId, loadDetail])

  useEffect(() => {
    const projectId = detail?.project.id ?? ''
    if (!projectId) {
      // eslint-disable-next-line react-hooks/set-state-in-effect
      setDetailTeamUsers([])
      setDetailTeamLoading(false)
      return
    }
    let cancelled = false
    setDetailTeamUsers([])
    setDetailTeamLoading(true)
    void fetchProjectUsers(projectId)
      .then((list) => {
        if (!cancelled) {
          setDetailTeamUsers(list)
        }
      })
      .catch((err) => {
        if (!cancelled) {
          setDetailTeamUsers([])
          fail(err, 'Не удалось загрузить участников проекта', setDetailError)
        }
      })
      .finally(() => {
        if (!cancelled) {
          setDetailTeamLoading(false)
        }
      })
    return () => {
      cancelled = true
    }
  }, [detail?.project.id, fail])

  useEffect(() => {
    if (!createOpen || !createForm.project_id) {
      // eslint-disable-next-line react-hooks/set-state-in-effect
      setCreateTeamUsers([])
      setCreateTeamLoading(false)
      return
    }
    let cancelled = false
    setCreateTeamUsers([])
    setCreateTeamLoading(true)
    void fetchProjectUsers(createForm.project_id)
      .then((list) => {
        if (cancelled) {
          return
        }
        setCreateTeamUsers(list)
        setCreateForm((prev) => {
          if (prev.assignee_id && !list.some((user) => user.id === prev.assignee_id)) {
            return { ...prev, assignee_id: '' }
          }
          return prev
        })
      })
      .catch((err) => {
        if (!cancelled) {
          setCreateTeamUsers([])
          fail(err, 'Не удалось загрузить участников проекта', setCreateError)
        }
      })
      .finally(() => {
        if (!cancelled) {
          setCreateTeamLoading(false)
        }
      })
    return () => {
      cancelled = true
    }
  }, [createOpen, createForm.project_id, fail])

  useEffect(() => {
    // Список тегов YouTrack загружается один раз при открытии раздела.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadTags()
  }, [loadTags])

  useEffect(() => {
    if (!selectedId && !createOpen) {
      return
    }
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    return () => {
      document.body.style.overflow = previousOverflow
    }
  }, [selectedId, createOpen])

  useEffect(() => {
    if (!selectedId) {
      return
    }
    lastFocusRef.current =
      document.activeElement instanceof HTMLElement ? document.activeElement : null
    const frame = window.requestAnimationFrame(() => taskCloseRef.current?.focus())
    return () => window.cancelAnimationFrame(frame)
  }, [selectedId])

  useEffect(() => {
    if (!createOpen) {
      return
    }
    const frame = window.requestAnimationFrame(() => {
      const dialog = createDialogRef.current
      const field = dialog?.querySelector<HTMLElement>(
        'input:not([disabled]), select:not([disabled]), textarea:not([disabled]), button:not([disabled])',
      )
      field?.focus()
    })
    return () => window.cancelAnimationFrame(frame)
  }, [createOpen])

  useEffect(() => {
    if (!createOpen) {
      return
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        if (!busy) {
          event.preventDefault()
          closeCreate()
        }
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const dialog = createDialogRef.current
      if (!dialog) {
        return
      }
      const focusable = Array.from(
        dialog.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      ).filter((element) => element.getAttribute('aria-hidden') !== 'true')
      if (focusable.length === 0) {
        event.preventDefault()
        dialog.focus()
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [createOpen, busy, closeCreate])

  useEffect(() => {
    if (!selectedId || createOpen) {
      return
    }
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        if (!busy) {
          event.preventDefault()
          closeDetail()
        }
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const panel = taskPanelRef.current
      if (!panel) {
        return
      }
      const focusable = Array.from(
        panel.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      ).filter((element) => element.getAttribute('aria-hidden') !== 'true')
      if (focusable.length === 0) {
        event.preventDefault()
        panel.focus()
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [selectedId, createOpen, busy, closeDetail])

  useEffect(() => {
    const timer = window.setInterval(() => {
      if (mode === 'board' && boardId) {
        void loadBoard(boardId, true)
      } else if (mode === 'my') {
        void loadMy(true)
      } else if (mode === 'search' && searchQuery) {
        void loadSearch(searchQuery, true)
      }
    }, POLL_INTERVAL_MS)
    return () => window.clearInterval(timer)
  }, [mode, boardId, searchQuery, loadBoard, loadMy, loadSearch])

  useEffect(() => {
    if (!selectedId) {
      return
    }
    const timer = window.setInterval(() => {
      void loadDetail(selectedId, true)
    }, POLL_INTERVAL_MS)
    return () => window.clearInterval(timer)
  }, [selectedId, loadDetail])

  const refreshAfterAction = useCallback(async () => {
    if (mode === 'board' && boardId) {
      await loadBoard(boardId, true)
    } else if (mode === 'my') {
      await loadMy(true)
    } else if (mode === 'search' && searchQuery) {
      await loadSearch(searchQuery, true)
    }
  }, [mode, boardId, searchQuery, loadBoard, loadMy, loadSearch])

  function applyIssueUpdate(updated: YtIssue) {
    setIssues((prev) => prev.map((item) => (item.id === updated.id ? { ...item, ...updated } : item)))
    setMyIssues((prev) => prev.map((item) => (item.id === updated.id ? { ...item, ...updated } : item)))
    setSearchResults((prev) =>
      prev.map((item) => (item.id === updated.id ? { ...item, ...updated } : item)),
    )
    if (selectedId === updated.id_readable) {
      setDetail(updated)
      if (!dirtyRef.current) {
        setForm(formFromIssue(updated))
      }
    }
  }

  function selectIssue(issueId: string) {
    if (issueId === selectedId) {
      return
    }
    setSelectedId(issueId)
    setDetail(null)
    setDetailError('')
    setDetailLoading(true)
    setCommentText('')
    setTagToAdd('')
    setActionError('')
  }

  async function moveIssue(issue: YtIssue, targetState: string) {
    if (busy || !targetState || issue.state === targetState) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const updated = await updateIssue(issue.id_readable, { state: targetState })
      applyIssueUpdate(updated)
      await refreshAfterAction()
    } catch (err) {
      fail(err, 'Не удалось сменить статус задачи', setActionError)
    } finally {
      setBusy(false)
    }
  }

  function handleDrop(event: DragEvent<HTMLElement>, column: YtColumn) {
    event.preventDefault()
    setDropColumn('')
    const issueId = event.dataTransfer.getData('text/plain') || draggingId
    setDraggingId('')
    const issue = issues.find((item) => item.id_readable === issueId)
    if (issue) {
      void moveIssue(issue, column.name)
    }
  }

  function updateForm(patch: Partial<IssueForm>) {
    dirtyRef.current = true
    setForm((prev) => ({ ...prev, ...patch }))
  }

  async function saveDetail(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!detail || busy) {
      return
    }
    const summary = form.summary.trim()
    if (!summary) {
      setActionError('Заголовок задачи не может быть пустым')
      return
    }
    const changes: YtIssueUpdate = {}
    if (summary !== detail.summary) {
      changes.summary = summary
    }
    if (form.description !== (detail.description ?? '')) {
      changes.description = form.description
    }
    if (form.state !== detail.state) {
      changes.state = form.state
    }
    const previousAssignee = detail.assignee?.id ?? ''
    if (form.assignee_id !== previousAssignee) {
      changes.assignee_id = form.assignee_id || null
    }
    if (Object.keys(changes).length === 0) {
      dirtyRef.current = false
      setActionError('')
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const updated = await updateIssue(detail.id_readable, changes)
      dirtyRef.current = false
      setDetail(updated)
      setForm(formFromIssue(updated))
      applyIssueUpdate(updated)
      await refreshAfterAction()
    } catch (err) {
      fail(err, 'Не удалось сохранить изменения задачи', setActionError)
    } finally {
      setBusy(false)
    }
  }

  function cancelDetailEdit() {
    if (!detail) {
      return
    }
    dirtyRef.current = false
    setForm(formFromIssue(detail))
    setActionError('')
  }

  async function submitComment(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!detail || busy || !commentText.trim()) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const comment = await addIssueComment(detail.id_readable, commentText.trim())
      setCommentText('')
      setDetail((prev) =>
        prev ? { ...prev, comments: [...(prev.comments ?? []), comment] } : prev,
      )
      void loadDetail(detail.id_readable, true)
    } catch (err) {
      fail(err, 'Не удалось отправить комментарий', setActionError)
    } finally {
      setBusy(false)
    }
  }

  async function addTagToDetail() {
    if (!detail || busy || !tagToAdd) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const updated = await addIssueTag(detail.id_readable, tagToAdd)
      applyIssueUpdate(updated)
      setTagToAdd('')
      await refreshAfterAction()
    } catch (err) {
      fail(err, 'Не удалось добавить тег', setActionError)
    } finally {
      setBusy(false)
    }
  }

  async function removeTagFromDetail(tagId: string) {
    if (!detail || busy) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const updated = await removeIssueTag(detail.id_readable, tagId)
      applyIssueUpdate(updated)
      await refreshAfterAction()
    } catch (err) {
      fail(err, 'Не удалось убрать тег', setActionError)
    } finally {
      setBusy(false)
    }
  }

  function openCreate() {
    const currentBoard = boards.find((item) => item.id === boardId) ?? board ?? boards[0]
    setCreateForm({
      project_id: currentBoard?.projects[0]?.id ?? '',
      summary: '',
      description: '',
      state: currentBoard?.columns[0]?.name ?? '',
      assignee_id: ytMe?.id ?? '',
    })
    setCreateError('')
    setCreateOpen(true)
  }

  async function submitCreate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) {
      return
    }
    if (!createForm.project_id) {
      setCreateError('Выберите проект из доступных досок')
      return
    }
    if (!createForm.summary.trim()) {
      setCreateError('Введите заголовок задачи')
      return
    }
    setBusy(true)
    setCreateError('')
    try {
      const issue = await createIssue({
        project_id: createForm.project_id,
        summary: createForm.summary.trim(),
        description: createForm.description,
        state: createForm.state || undefined,
        assignee_id: createForm.assignee_id || undefined,
      })
      setCreateOpen(false)
      const targetBoardId = boardId || boards[0]?.id || ''
      if (mode !== 'board') {
        setMode('board')
      }
      if (targetBoardId) {
        await loadBoard(targetBoardId, true)
      }
      dirtyRef.current = false
      selectIssue(issue.id_readable)
      await refreshAfterAction()
    } catch (err) {
      fail(err, 'Не удалось создать задачу', setCreateError)
    } finally {
      setBusy(false)
    }
  }

  function submitSearch(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const query = searchInput.trim()
    if (!query) {
      return
    }
    setActionError('')
    if (mode === 'search' && query === searchQuery) {
      void loadSearch(query)
      return
    }
    setMode('search')
    setSearchQuery(query)
  }

  function openBoardMode() {
    setMode('board')
    setActionError('')
  }

  function openMyMode() {
    setMode('my')
    setActionError('')
  }

  function handleBoardChange(nextBoardId: string) {
    setBoardId(nextBoardId)
    setMode('board')
    setExpandedColumns(new Set())
    setActionError('')
  }

  function toggleColumn(columnName: string) {
    setExpandedColumns((prev) => {
      const next = new Set(prev)
      if (next.has(columnName)) {
        next.delete(columnName)
      } else {
        next.add(columnName)
      }
      return next
    })
  }

  const currentBoard = board ?? boards.find((item) => item.id === boardId) ?? null
  const knownStates = new Set(currentBoard?.columns.map((column) => column.name) ?? [])
  const extraStates = Array.from(new Set(issues.map((issue) => issue.state))).filter(
    (state) => state && !knownStates.has(state),
  )
  const columns: YtColumn[] = [
    ...(currentBoard?.columns ?? []),
    ...extraStates.map((name) => ({
      id: `state-${name}`,
      name,
      ordinal: null,
      is_resolved: false,
    })),
  ]
  const stateOptions = columns.map((column) => column.name).filter((name) => name)
  if (detail?.state && !stateOptions.includes(detail.state)) {
    stateOptions.push(detail.state)
  }
  if (form.state && !stateOptions.includes(form.state)) {
    stateOptions.push(form.state)
  }
  const detailTeamIds = new Set(detailTeamUsers.map((user) => user.id))
  const assigneeOptions = [...detailTeamUsers]
  if (detail?.assignee && !assigneeOptions.some((user) => user.id === detail.assignee?.id)) {
    assigneeOptions.push(detail.assignee)
  }

  const detailTagIds = new Set((detail?.tags ?? []).map((tag) => tag.id))
  const availableTags = allTags.filter((tag) => !detailTagIds.has(tag.id))

  const visibleCount =
    mode === 'board' ? issues.length : mode === 'my' ? myIssues.length : searchResults.length
  const metricCaption =
    mode === 'board' ? 'задач на доске' : mode === 'my' ? 'моих открытых задач' : 'найдено задач'
  const lede =
    mode === 'board'
      ? `Доска «${currentBoard?.name ?? '…'}» из YouTrack: ${currentBoard?.columns.length ?? 0} колонок, перетаскивание карточек меняет статус, опрос каждые 12 секунд.`
      : mode === 'my'
        ? 'Открытые задачи, назначенные на вашу учётную запись YouTrack; список обновляется каждые 12 секунд.'
        : `Поиск по номеру или названию в YouTrack: «${searchQuery}».`

  function renderList(list: YtIssue[], emptyText: string) {
    if (list.length === 0) {
      return <p className="yt-muted">{emptyText}</p>
    }
    return (
      <ul className="yt-issue-list">
        {list.map((issue) => (
          <li key={issue.id}>
            <button
              type="button"
              className="yt-list-row"
              aria-current={selectedId === issue.id_readable ? 'true' : undefined}
              onClick={() => {
                dirtyRef.current = false
                selectIssue(issue.id_readable)
              }}
            >
              <span className="yt-card-id">{issue.id_readable}</span>
              <span className="yt-list-row__summary">{issue.summary}</span>
              <span className="yt-list-row__meta">
                {issue.project.short_name && (
                  <span className="yt-badge">{issue.project.short_name}</span>
                )}
                {issue.state && <span className={stateClass(issue.state)}>{issue.state}</span>}
                {issue.assignee?.login && <span className="yt-badge">{issue.assignee.login}</span>}
              </span>
            </button>
          </li>
        ))}
      </ul>
    )
  }

  return (
    <div className="yt-root">
      <main className="yt-page" id="main">
        <header className="yt-page-head">
          <div className="yt-page-head__text">
            <h1>{mode === 'board' ? `Доска ${currentBoard?.name ?? 'YouTrack'}` : mode === 'my' ? 'Мои задачи' : 'Поиск задач'}</h1>
            <p className="yt-lede">{lede}</p>
          </div>
          <div className="yt-page-head__metric">
            <p className="yt-head-metric" aria-label={`${visibleCount} ${metricCaption}`}>
              {visibleCount}
            </p>
            <p className="yt-head-metric__cap">{metricCaption}</p>
          </div>
        </header>

        <div className="yt-toolbar">
          <div className="yt-cluster">
            <label className="yt-field yt-field--board" htmlFor="yt-board-select">
              <span className="yt-visually-hidden">Доска</span>
              <select
                id="yt-board-select"
                value={boardId}
                onChange={(event) => handleBoardChange(event.target.value)}
                disabled={boards.length === 0}
              >
                {boards.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.name}
                  </option>
                ))}
              </select>
            </label>
            <div className="yt-chips" role="group" aria-label="Фильтр задач">
              <button
                type="button"
                className="yt-chip"
                aria-pressed={mode === 'board'}
                onClick={openBoardMode}
              >
                Все задачи
              </button>
              <button
                type="button"
                className="yt-chip"
                aria-pressed={mode === 'my'}
                onClick={openMyMode}
              >
                Мои задачи
              </button>
            </div>
          </div>
          <div className="yt-cluster">
            <form className="yt-search" role="search" onSubmit={submitSearch}>
              <label className="yt-visually-hidden" htmlFor="yt-search">
                Поиск по номеру или названию
              </label>
              <input
                id="yt-search"
                type="search"
                value={searchInput}
                placeholder="WR-3 или Сервер"
                onChange={(event) => setSearchInput(event.target.value)}
              />
              <button type="submit" className="yt-btn">
                Найти
              </button>
            </form>
            <button
              type="button"
              className="yt-btn yt-btn--primary"
              onClick={openCreate}
              disabled={boards.length === 0}
              ref={createTriggerRef}
            >
              Создать задачу
            </button>
          </div>
        </div>

        {error && (
          <p className="yt-error" role="alert">
            {error}
          </p>
        )}
        {actionError && (
          <p className="yt-error" role="alert">
            {actionError}
          </p>
        )}

        {mode === 'board' && (
          <section className="yt-panel" aria-labelledby="yt-board-title">
            <div className="yt-panel__head">
              <h2 className="yt-panel__title" id="yt-board-title">
                Канбан
              </h2>
              <span className="yt-panel__meta">
                {loading ? 'обновляем…' : 'источник правды — YouTrack, опрос каждые 12 с'}
              </span>
            </div>
            {!currentBoard ? (
              <p className="yt-muted">{loading ? 'Загрузка…' : 'Доски недоступны.'}</p>
            ) : loading && issues.length === 0 ? (
              <p className="yt-muted">Загрузка задач…</p>
            ) : issues.length === 0 ? (
              <div className="yt-empty">
                <p className="yt-empty__title">На доске «{currentBoard.name}» пока нет задач</p>
                <p className="yt-muted">
                  Создайте задачу в проекте доски — она появится в первой колонке и синхронизируется с YouTrack.
                </p>
                <button
                  type="button"
                  className="yt-btn yt-btn--primary"
                  onClick={openCreate}
                  disabled={boards.length === 0}
                >
                  Создать задачу
                </button>
              </div>
            ) : (
              <div
                className="yt-board-wrap"
                tabIndex={0}
                role="region"
                aria-label={`Канбан доски ${currentBoard.name}, горизонтальная прокрутка`}
              >
                {busy && <p className="yt-panel__meta">Сохраняем изменение в YouTrack…</p>}
                <div className="yt-board">
                  {columns.map((column) => {
                    const columnIssues = issues.filter((issue) => issue.state === column.name)
                    const isDrop = dropColumn === column.name && column.name
                    const isExpanded = expandedColumns.has(column.name)
                    const visibleIssues = isExpanded
                      ? columnIssues
                      : columnIssues.slice(0, COLUMN_PREVIEW_LIMIT)
                    const hiddenCount = columnIssues.length - visibleIssues.length
                    return (
                      <section
                        key={column.id}
                        className={`yt-kcol${isDrop ? ' yt-kcol--drop' : ''}${column.is_resolved ? ' yt-kcol--done' : ''}`}
                        aria-label={`${column.name}, ${columnIssues.length} задач`}
                        onDragOver={(event) => {
                          if (!column.name) {
                            return
                          }
                          event.preventDefault()
                          event.dataTransfer.dropEffect = 'move'
                          setDropColumn(column.name)
                        }}
                        onDragLeave={() => {
                          if (dropColumn === column.name) {
                            setDropColumn('')
                          }
                        }}
                        onDrop={(event) => handleDrop(event, column)}
                      >
                        <div className="yt-kcol__head">
                          <h3 className="yt-kcol__title">{column.name}</h3>
                          <span className="yt-kcol__count">{columnIssues.length}</span>
                        </div>
                        {columnIssues.length === 0 ? null : (
                          <>
                            {visibleIssues.map((issue) => (
                              <button
                                key={issue.id}
                                type="button"
                                className={`yt-kcard${selectedId === issue.id_readable ? ' yt-kcard--active' : ''}${draggingId === issue.id_readable ? ' yt-kcard--dragging' : ''}`}
                                draggable={!busy}
                                onDragStart={(event) => {
                                  event.dataTransfer.setData('text/plain', issue.id_readable)
                                  event.dataTransfer.effectAllowed = 'move'
                                  setDraggingId(issue.id_readable)
                                }}
                                onDragEnd={() => {
                                  setDraggingId('')
                                  setDropColumn('')
                                }}
                                onClick={() => {
                                  dirtyRef.current = false
                                  selectIssue(issue.id_readable)
                                }}
                              >
                                <span className="yt-card-id">{issue.id_readable}</span>
                                <span className="yt-kcard__title">{issue.summary}</span>
                                <span className="yt-kcard__meta">
                                  {issue.assignee?.login || 'Не назначен'}
                                </span>
                              </button>
                            ))}
                            {columnIssues.length > COLUMN_PREVIEW_LIMIT && (
                              <button
                                type="button"
                                className="yt-kcol__more"
                                aria-expanded={isExpanded}
                                onClick={() => toggleColumn(column.name)}
                              >
                                {isExpanded
                                  ? 'Свернуть'
                                  : `Ещё ${tasksLabel(hiddenCount)}`}
                              </button>
                            )}
                          </>
                        )}
                      </section>
                    )
                  })}
                </div>
              </div>
            )}
          </section>
        )}

        {mode === 'my' && (
          <section className="yt-panel" aria-labelledby="yt-my-title">
            <div className="yt-panel__head">
              <h2 className="yt-panel__title" id="yt-my-title">
                Мои задачи
              </h2>
              <span className="yt-panel__meta">
                {loading ? 'обновляем…' : 'назначены на меня, не выполнены'}
              </span>
            </div>
            {loading && myIssues.length === 0 ? (
              <p className="yt-muted">Загрузка…</p>
            ) : (
              renderList(myIssues, 'Нет открытых задач, назначенных на вас.')
            )}
          </section>
        )}

        {mode === 'search' && (
          <section className="yt-panel" aria-labelledby="yt-search-title">
            <div className="yt-panel__head">
              <h2 className="yt-panel__title" id="yt-search-title">
                Результаты поиска
              </h2>
              <span className="yt-panel__meta">{searchQuery}</span>
            </div>
            {loading && searchResults.length === 0 ? (
              <p className="yt-muted">Загрузка…</p>
            ) : (
              renderList(searchResults, 'Ничего не найдено.')
            )}
          </section>
        )}

        {selectedId && (
          <>
            <div
              className="yt-task-backdrop"
              role="presentation"
              onClick={() => {
                if (!busy) {
                  closeDetail()
                }
              }}
            />
            <section
              className="yt-panel yt-task-panel"
              aria-labelledby="yt-detail-title"
              aria-modal="true"
              role="dialog"
              ref={taskPanelRef}
              tabIndex={-1}
            >
              <div className="yt-drawer-bar">
                <span className="yt-panel__meta">Задача YouTrack</span>
                <button
                  type="button"
                  className="yt-drawer-close"
                  onClick={closeDetail}
                  disabled={busy}
                  ref={taskCloseRef}
                  aria-label="Закрыть панель задачи"
                >
                  <svg viewBox="0 0 20 20" width="16" height="16" aria-hidden="true" focusable="false">
                    <path
                      d="M5 5l10 10M15 5L5 15"
                      fill="none"
                      stroke="currentColor"
                      strokeWidth="1.8"
                      strokeLinecap="round"
                    />
                  </svg>
                  Закрыть
                </button>
              </div>
            {detailError && (
              <p className="yt-error" role="alert">
                {detailError}
              </p>
            )}
            {detailLoading && !detail && !detailError && (
              <p className="yt-muted">Загрузка задачи…</p>
            )}
            {detail && (
              <>
                <div className="yt-task-panel__head">
                  <div className="yt-cluster">
                    <span className="yt-task-id">{detail.id_readable}</span>
                    {detail.state && <span className={stateClass(detail.state)}>{detail.state}</span>}
                    <span className="yt-badge yt-badge--cyan">
                      Исполнитель: {detail.assignee?.login || 'не назначен'}
                    </span>
                  </div>
                  <span className="yt-panel__meta">
                    {detail.project.name || detail.project.short_name}; изменения сохраняются в YouTrack
                    сразу
                  </span>
                </div>
                <h2 className="yt-task-title" id="yt-detail-title">
                  {detail.summary}
                </h2>

                <form className="yt-task-form" onSubmit={saveDetail}>
                  <label className="yt-field yt-field--wide">
                    <span className="yt-field__label">Заголовок</span>
                    <input
                      value={form.summary}
                      onChange={(event) => updateForm({ summary: event.target.value })}
                      disabled={busy}
                      maxLength={255}
                    />
                  </label>
                  <label className="yt-field">
                    <span className="yt-field__label">Статус</span>
                    <select
                      value={form.state}
                      onChange={(event) => updateForm({ state: event.target.value })}
                      disabled={busy}
                    >
                      {stateOptions.map((state) => (
                        <option key={state} value={state}>
                          {state}
                        </option>
                      ))}
                    </select>
                  </label>
                  <label className="yt-field">
                    <span className="yt-field__label">Исполнитель</span>
                    <select
                      value={form.assignee_id}
                      onChange={(event) => updateForm({ assignee_id: event.target.value })}
                      disabled={busy || detailTeamLoading}
                    >
                      <option value="">Не назначен</option>
                      {assigneeOptions.map((user) => {
                        const inTeam = detailTeamIds.has(user.id)
                        return (
                          <option key={user.id} value={user.id} disabled={!inTeam}>
                            {user.full_name || user.login}
                            {inTeam ? '' : ' (не в команде проекта)'}
                          </option>
                        )
                      })}
                    </select>
                    {detailTeamLoading && (
                      <span className="yt-field__hint">Загрузка участников проекта…</span>
                    )}
                  </label>
                  <label className="yt-field yt-field--wide">
                    <span className="yt-field__label">Описание</span>
                    <textarea
                      value={form.description}
                      onChange={(event) => updateForm({ description: event.target.value })}
                      disabled={busy}
                      placeholder="Описание задачи"
                    />
                  </label>
                  <div className="yt-field yt-field--wide">
                    <span className="yt-field__label">Теги</span>
                    {(detail.tags?.length ?? 0) > 0 ? (
                      <ul className="yt-tag-list">
                        {detail.tags?.map((tag) => (
                          <li key={tag.id} className="yt-tag">
                            <span>{tag.name}</span>
                            <button
                              type="button"
                              className="yt-tag__remove"
                              onClick={() => void removeTagFromDetail(tag.id)}
                              disabled={busy}
                              aria-label={`Убрать тег ${tag.name}`}
                              title={`Убрать тег ${tag.name}`}
                            >
                              ×
                            </button>
                          </li>
                        ))}
                      </ul>
                    ) : (
                      <p className="yt-muted">Тегов нет.</p>
                    )}
                    <div className="yt-tag-add">
                      <select
                        value={tagToAdd}
                        onChange={(event) => setTagToAdd(event.target.value)}
                        disabled={busy || tagsLoading}
                        aria-label="Тег для добавления"
                      >
                        <option value="">
                          {tagsLoading
                            ? 'Загрузка тегов…'
                            : availableTags.length > 0
                              ? 'Выберите тег'
                              : 'Все теги добавлены'}
                        </option>
                        {availableTags.map((tag) => (
                          <option key={tag.id} value={tag.id}>
                            {tag.name}
                          </option>
                        ))}
                      </select>
                      <button
                        type="button"
                        className="yt-btn"
                        onClick={() => void addTagToDetail()}
                        disabled={busy || tagsLoading || !tagToAdd}
                      >
                        Добавить тег
                      </button>
                    </div>
                    {tagsError && (
                      <p className="yt-field__hint yt-tag-error">
                        {tagsError}{' '}
                        <button
                          type="button"
                          className="yt-btn yt-btn--small"
                          onClick={() => void loadTags()}
                          disabled={tagsLoading}
                        >
                          Повторить
                        </button>
                      </p>
                    )}
                  </div>
                  <div className="yt-task-actions yt-field--wide">
                    <button type="submit" className="yt-btn yt-btn--primary" disabled={busy}>
                      Сохранить изменения
                    </button>
                    <button
                      type="button"
                      className="yt-btn"
                      onClick={cancelDetailEdit}
                      disabled={busy}
                    >
                      Отменить
                    </button>
                    <span className="yt-field__hint">
                      При ошибке API введённые значения останутся на месте.
                    </span>
                  </div>
                </form>

                <div className="yt-section-head">
                  <h3 className="yt-panel__title">Комментарии</h3>
                  <p className="yt-panel__meta">
                    {detail.comments?.length ?? 0} комментариев
                  </p>
                </div>
                {(detail.comments?.length ?? 0) === 0 ? (
                  <p className="yt-muted">Комментариев пока нет.</p>
                ) : (
                  <ul className="yt-comment-list">
                    {detail.comments?.map((comment) => (
                      <li key={comment.id} className="yt-comment">
                        <div className="yt-comment__head">
                          <strong>{comment.author?.login || 'YouTrack'}</strong>
                          <span>{formatTimestamp(comment.created)}</span>
                        </div>
                        <p className="yt-comment__text">{comment.text}</p>
                      </li>
                    ))}
                  </ul>
                )}

                <form className="yt-comment-form" onSubmit={submitComment}>
                  <label className="yt-field" htmlFor="yt-comment-text">
                    <span className="yt-field__label">Новый комментарий</span>
                    <textarea
                      id="yt-comment-text"
                      value={commentText}
                      placeholder="Текст комментария уйдёт в YouTrack"
                      onChange={(event) => setCommentText(event.target.value)}
                      disabled={busy}
                    />
                  </label>
                  <div className="yt-task-actions">
                    <button
                      type="submit"
                      className="yt-btn yt-btn--primary"
                      disabled={busy || !commentText.trim()}
                    >
                      Отправить комментарий
                    </button>
                  </div>
                </form>
              </>
            )}
            </section>
          </>
        )}
      </main>

      {createOpen && (
        <div
          className="yt-modal-backdrop"
          role="presentation"
          onClick={(event) => {
            if (event.target === event.currentTarget && !busy) {
              closeCreate()
            }
          }}
        >
          <div
            className="yt-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="yt-create-title"
            ref={createDialogRef}
            tabIndex={-1}
          >
            <h2 className="yt-dialog-title" id="yt-create-title">
              Создать задачу
            </h2>
            <p className="yt-muted">
              Задача появится в выбранной доске YouTrack сразу после отправки. Номер присвоит
              YouTrack.
            </p>
            {createError && (
              <p className="yt-error" role="alert">
                {createError}
              </p>
            )}
            <form className="yt-create-form" onSubmit={submitCreate}>
              <label className="yt-field">
                <span className="yt-field__label">Проект</span>
                <select
                  value={createForm.project_id}
                  onChange={(event) =>
                    setCreateForm((prev) => ({ ...prev, project_id: event.target.value }))
                  }
                  disabled={busy}
                >
                  {(currentBoard?.projects ?? boards[0]?.projects ?? []).map((project) => (
                    <option key={project.id} value={project.id}>
                      {project.name} ({project.short_name})
                    </option>
                  ))}
                </select>
              </label>
              <label className="yt-field">
                <span className="yt-field__label">Заголовок</span>
                <input
                  value={createForm.summary}
                  onChange={(event) =>
                    setCreateForm((prev) => ({ ...prev, summary: event.target.value }))
                  }
                  placeholder="Короткое название задачи"
                  disabled={busy}
                  maxLength={255}
                />
              </label>
              <label className="yt-field">
                <span className="yt-field__label">Описание</span>
                <textarea
                  value={createForm.description}
                  onChange={(event) =>
                    setCreateForm((prev) => ({ ...prev, description: event.target.value }))
                  }
                  placeholder="Что нужно сделать и по какому признаку принять результат"
                  disabled={busy}
                />
              </label>
              <div className="yt-create-row">
                <label className="yt-field">
                  <span className="yt-field__label">Статус</span>
                  <select
                    value={createForm.state}
                    onChange={(event) =>
                      setCreateForm((prev) => ({ ...prev, state: event.target.value }))
                    }
                    disabled={busy}
                  >
                    {(currentBoard?.columns ?? []).map((column) => (
                      <option key={column.id} value={column.name}>
                        {column.name}
                      </option>
                    ))}
                  </select>
                </label>
                <label className="yt-field">
                  <span className="yt-field__label">Исполнитель</span>
                  <select
                    value={createForm.assignee_id}
                    onChange={(event) =>
                      setCreateForm((prev) => ({ ...prev, assignee_id: event.target.value }))
                    }
                    disabled={busy || createTeamLoading}
                  >
                    <option value="">Не назначен</option>
                    {createTeamUsers.map((user) => (
                      <option key={user.id} value={user.id}>
                        {user.full_name || user.login}
                      </option>
                    ))}
                  </select>
                  {createTeamLoading && (
                    <span className="yt-field__hint">Загрузка участников проекта…</span>
                  )}
                </label>
              </div>
              <div className="yt-dialog-actions">
                <button
                  type="button"
                  className="yt-btn"
                  onClick={closeCreate}
                  disabled={busy}
                >
                  Отмена
                </button>
                <button type="submit" className="yt-btn yt-btn--primary" disabled={busy}>
                  Создать задачу
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  )
}
