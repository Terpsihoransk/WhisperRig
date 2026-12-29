export type YtBoardChoice = {
  id: string
  projects: Array<{ name: string; short_name: string }>
}

export function pickInitialBoardId(
  boards: YtBoardChoice[],
  storedId: string | null | undefined,
  login: string | null | undefined,
): string {
  if (storedId && boards.some((board) => board.id === storedId)) {
    return storedId
  }
  const normalizedLogin = (login ?? '').trim().toLowerCase()
  if (normalizedLogin) {
    const own = boards.find((board) =>
      board.projects.some((project: { name: string; short_name: string }) =>
        `${project.name} ${project.short_name}`.toLowerCase().includes(normalizedLogin),
      ),
    )
    if (own) {
      return own.id
    }
  }
  return boards[0]?.id ?? ''
}
