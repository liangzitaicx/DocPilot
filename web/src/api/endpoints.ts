import { apiRequest } from './http'
import type {
  AdminUserResponse,
  AuditLogRow,
  AuthUser,
  CreateKbRequest,
  CreateUserRequest,
  DeptRequest,
  DeptResponse,
  DocumentChunkResponse,
  DocumentContentResponse,
  DocumentResponse,
  KbResponse,
  LoginResponse,
  ResetPasswordRequest,
  UpdateUserRequest,
  UploadDocumentResult,
} from '@/types/api'

export const authApi = {
  login(username: string, password: string) {
    return apiRequest<LoginResponse>('/api/auth/login', {
      method: 'POST',
      body: { username, password },
      skipAuthRedirect: true,
    })
  },
  me() {
    return apiRequest<AuthUser>('/api/auth/me')
  },
}

export const kbApi = {
  list() {
    return apiRequest<KbResponse[]>('/api/kbs')
  },
  create(payload: CreateKbRequest) {
    return apiRequest<KbResponse>('/api/kbs', {
      method: 'POST',
      body: payload,
    })
  },
  delete(kbId: number) {
    return apiRequest<null>(`/api/kbs/${kbId}`, {
      method: 'DELETE',
    })
  },
}

export const documentApi = {
  list(kbId: number, page = 0, size = 50) {
    return apiRequest<DocumentResponse[]>(`/api/kbs/${kbId}/documents?page=${page}&size=${size}`)
  },
  upload(kbId: number, file: File) {
    const formData = new FormData()
    formData.append('file', file)
    return apiRequest<UploadDocumentResult>(`/api/kbs/${kbId}/documents`, {
      method: 'POST',
      body: formData,
      isFormData: true,
    })
  },
  retry(docId: number) {
    return apiRequest<null>(`/api/documents/${docId}/retry`, {
      method: 'POST',
    })
  },
  delete(docId: number) {
    return apiRequest<null>(`/api/documents/${docId}`, {
      method: 'DELETE',
    })
  },
  content(docId: number) {
    return apiRequest<DocumentContentResponse>(`/api/documents/${docId}/content`)
  },
  chunks(docId: number) {
    return apiRequest<DocumentChunkResponse[]>(`/api/documents/${docId}/chunks`)
  },
}

export const auditApi = {
  list(page = 0, size = 20) {
    return apiRequest<AuditLogRow[]>(`/api/audit/logs?page=${page}&size=${size}`)
  },
}

export const adminApi = {
  listDepts() {
    return apiRequest<DeptResponse[]>('/api/admin/depts')
  },
  createDept(payload: DeptRequest) {
    return apiRequest<DeptResponse>('/api/admin/depts', {
      method: 'POST',
      body: payload,
    })
  },
  updateDept(deptId: number, payload: DeptRequest) {
    return apiRequest<DeptResponse>(`/api/admin/depts/${deptId}`, {
      method: 'PUT',
      body: payload,
    })
  },
  deleteDept(deptId: number) {
    return apiRequest<null>(`/api/admin/depts/${deptId}`, {
      method: 'DELETE',
    })
  },
  listUsers() {
    return apiRequest<AdminUserResponse[]>('/api/admin/users')
  },
  createUser(payload: CreateUserRequest) {
    return apiRequest<AdminUserResponse>('/api/admin/users', {
      method: 'POST',
      body: payload,
    })
  },
  updateUser(userId: number, payload: UpdateUserRequest) {
    return apiRequest<AdminUserResponse>(`/api/admin/users/${userId}`, {
      method: 'PUT',
      body: payload,
    })
  },
  resetPassword(userId: number, payload: ResetPasswordRequest) {
    return apiRequest<null>(`/api/admin/users/${userId}/password`, {
      method: 'PUT',
      body: payload,
    })
  },
}

export const healthApi = {
  check() {
    return apiRequest<{ status: string; service: string }>('/api/health', {
      skipAuthRedirect: true,
    })
  },
}
