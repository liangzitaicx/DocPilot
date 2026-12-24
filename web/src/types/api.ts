export interface ApiResponse<T> {
  code: number
  message: string
  data: T
}

export type UserRole = 'ADMIN' | 'EDITOR' | 'USER'

export interface AuthUser {
  userId: number
  username: string
  role: UserRole
  deptId: number | null
}

export interface LoginResponse {
  token: string
  user: AuthUser
}

export type KbVisibility = 'PUBLIC' | 'DEPT' | 'PRIVATE'

export interface KbResponse {
  id: number
  name: string
  description: string | null
  visibility: KbVisibility
  deptId: number | null
  ownerId: number
  cacheVer: number
  createdAt: string
  updatedAt: string
}

export interface CreateKbRequest {
  name: string
  description?: string
  visibility: KbVisibility
  deptId?: number | null
}

export type DocumentFileType = 'MD' | 'TXT' | 'PDF'
export type DocumentStatus = 'PENDING' | 'PARSING' | 'INDEXING' | 'READY' | 'FAILED'

export interface DocumentResponse {
  id: number
  kbId: number
  title: string
  fileType: DocumentFileType
  fileSize: number
  contentHash: string
  status: DocumentStatus
  chunkCount: number
  retryCount: number
  errorMsg: string | null
  uploadedBy: number
  createdAt: string
  updatedAt: string
}

export interface UploadDocumentResult {
  document: DocumentResponse
  deduplicated: boolean
}

export interface DocumentContentResponse {
  id: number
  title: string
  fileType: DocumentFileType
  previewable: boolean
  content: string
}

export interface DocumentChunkResponse {
  id: number
  chunkIndex: number
  sectionPath: string | null
  content: string
  tokenCount: number
  startLine?: number | null
  endLine?: number | null
}

export interface ChatRequest {
  question: string
  kbIds: number[]
  sessionId?: string
}

export interface CitationCard {
  index: number
  chunkId: number
  documentId?: number
  docTitle: string
  sectionPath: string | null
  snippet: string
  startLine?: number | null
  endLine?: number | null
}

export interface SseMetaPayload {
  sessionId: string
  cacheHit: boolean
  refused: boolean
}

export interface SseDeltaPayload {
  text: string
}

export interface SseDonePayload {
  latencyMs: number
  invalidCitationsRemoved: number
  unverifiedTokens: string[]
}

export interface SseErrorPayload {
  message: string
}

export interface AuditLogRow {
  id: number
  sessionId: string
  userId: number | null
  kbIds: number[] | null
  question: string
  answer: string
  citedChunkIds: number[] | null
  invalidCitationsRemoved: number
  refused: boolean
  cacheHit: boolean
  topSimilarity: number | null
  latencyMs: number
  createdAt: string
}

export interface DeptResponse {
  id: number
  name: string
  userCount: number
  kbCount: number
  createdAt: string
}

export interface DeptRequest {
  name: string
}

export interface AdminUserResponse {
  id: number
  username: string
  role: UserRole
  deptId: number | null
  deptName: string | null
  enabled: boolean
  createdAt: string
}

export interface CreateUserRequest {
  username: string
  password: string
  role: UserRole
  deptId: number | null
}

export interface UpdateUserRequest {
  role: UserRole
  deptId: number | null
  enabled: boolean
}

export interface ResetPasswordRequest {
  newPassword: string
}
