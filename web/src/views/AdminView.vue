<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { adminApi } from '@/api/endpoints'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useToast } from '@/stores/toast'
import type { AdminUserResponse, DeptResponse, UserRole } from '@/types/api'
import { formatDateTime, formatShortTime } from '@/utils/format'
import {
  Users,
  Building2,
  Plus,
  RefreshCw,
  Pencil,
  KeyRound,
  Trash2,
  X,
  Loader2,
  ShieldAlert,
} from 'lucide-vue-next'

type AdminTab = 'users' | 'depts'

const auth = useAuthStore()
const toast = useToast()

const activeTab = ref<AdminTab>('users')

const users = ref<AdminUserResponse[]>([])
const depts = ref<DeptResponse[]>([])
const loadingUsers = ref(false)
const loadingDepts = ref(false)

// Create User Modal
const showCreateUserModal = ref(false)
const creatingUser = ref(false)
const createUserForm = ref<{
  username: string
  password: string
  role: UserRole
  deptId: number | null
}>({
  username: '',
  password: '',
  role: 'USER',
  deptId: null,
})

// Edit User Modal
const editingUser = ref<AdminUserResponse | null>(null)
const updatingUser = ref(false)
const editUserForm = ref<{
  role: UserRole
  deptId: number | null
  enabled: boolean
}>({
  role: 'USER',
  deptId: null,
  enabled: true,
})

// Reset Password Modal
const resettingUser = ref<AdminUserResponse | null>(null)
const resettingPassword = ref(false)
const newPassword = ref('')

// Create / Rename Dept Modal
const showDeptModal = ref(false)
const editingDept = ref<DeptResponse | null>(null)
const savingDept = ref(false)
const deptNameInput = ref('')

// Delete Dept Confirm Modal
const deletingDept = ref<DeptResponse | null>(null)
const confirmDeletingDept = ref(false)

const isEditingSelf = computed(
  () => editingUser.value !== null && editingUser.value.id === auth.user.value?.userId,
)

const roleBadgeClass: Record<UserRole, string> = {
  ADMIN: 'bg-indigo-50 text-indigo-700 border-indigo-200',
  EDITOR: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  USER: 'bg-slate-100 text-slate-600 border-slate-200',
}

function showError(err: unknown, fallback: string) {
  if (err instanceof ApiError) {
    toast.error(err.message, err.code > 0 ? err.code : undefined)
  } else {
    toast.error(fallback)
  }
}

async function fetchUsers() {
  loadingUsers.value = true
  try {
    users.value = await adminApi.listUsers()
  } catch (err) {
    showError(err, '加载账号列表失败')
  } finally {
    loadingUsers.value = false
  }
}

async function fetchDepts() {
  loadingDepts.value = true
  try {
    depts.value = await adminApi.listDepts()
  } catch (err) {
    showError(err, '加载部门列表失败')
  } finally {
    loadingDepts.value = false
  }
}

async function refreshAll() {
  await Promise.all([fetchUsers(), fetchDepts()])
}

function openCreateUserModal() {
  createUserForm.value = {
    username: '',
    password: '',
    role: 'USER',
    deptId: depts.value.length > 0 ? depts.value[0].id : null,
  }
  showCreateUserModal.value = true
}

async function handleCreateUser() {
  const uname = createUserForm.value.username.trim()
  if (uname.length < 3 || uname.length > 64) {
    toast.warning('用户名长度需在 3 到 64 个字符之间')
    return
  }
  if (createUserForm.value.password.length < 6) {
    toast.warning('初始密码至少需要 6 位字符')
    return
  }
  if (createUserForm.value.deptId === null) {
    toast.warning('请选择所属部门')
    return
  }

  creatingUser.value = true
  try {
    const created = await adminApi.createUser({
      username: uname,
      password: createUserForm.value.password,
      role: createUserForm.value.role,
      deptId: createUserForm.value.deptId,
    })
    toast.success(`账号「${created.username}」创建成功`)
    showCreateUserModal.value = false
    await refreshAll()
  } catch (err) {
    showError(err, '创建账号失败')
  } finally {
    creatingUser.value = false
  }
}

function openEditUserModal(row: AdminUserResponse) {
  editingUser.value = row
  editUserForm.value = {
    role: row.role,
    deptId: row.deptId,
    enabled: row.enabled,
  }
}

async function handleUpdateUser() {
  if (!editingUser.value) return
  if (editUserForm.value.deptId === null) {
    toast.warning('请选择所属部门')
    return
  }

  updatingUser.value = true
  try {
    const updated = await adminApi.updateUser(editingUser.value.id, {
      role: isEditingSelf.value ? editingUser.value.role : editUserForm.value.role,
      deptId: editUserForm.value.deptId,
      enabled: isEditingSelf.value ? true : editUserForm.value.enabled,
    })
    toast.success(`账号「${updated.username}」已更新`)
    editingUser.value = null
    await refreshAll()
  } catch (err) {
    showError(err, '更新账号失败')
  } finally {
    updatingUser.value = false
  }
}

function openResetPasswordModal(row: AdminUserResponse) {
  resettingUser.value = row
  newPassword.value = ''
}

function closeResetPasswordModal() {
  resettingUser.value = null
  newPassword.value = ''
}

async function handleResetPassword() {
  if (!resettingUser.value) return
  if (newPassword.value.length < 6) {
    toast.warning('新密码至少需要 6 位字符')
    return
  }

  resettingPassword.value = true
  try {
    await adminApi.resetPassword(resettingUser.value.id, {
      newPassword: newPassword.value,
    })
    toast.success(`已重置账号「${resettingUser.value.username}」的密码`)
    newPassword.value = ''
    resettingUser.value = null
  } catch (err) {
    showError(err, '重置密码失败')
  } finally {
    resettingPassword.value = false
  }
}

function openCreateDeptModal() {
  editingDept.value = null
  deptNameInput.value = ''
  showDeptModal.value = true
}

function openRenameDeptModal(dept: DeptResponse) {
  editingDept.value = dept
  deptNameInput.value = dept.name
  showDeptModal.value = true
}

async function handleSaveDept() {
  const name = deptNameInput.value.trim()
  if (!name || name.length > 64) {
    toast.warning('部门名称不能为空且不超过 64 个字符')
    return
  }

  savingDept.value = true
  try {
    if (editingDept.value) {
      const updated = await adminApi.updateDept(editingDept.value.id, { name })
      toast.success(`部门已重命名为「${updated.name}」`)
    } else {
      const created = await adminApi.createDept({ name })
      toast.success(`部门「${created.name}」创建成功`)
    }
    showDeptModal.value = false
    await refreshAll()
  } catch (err) {
    showError(err, editingDept.value ? '重命名部门失败' : '创建部门失败')
  } finally {
    savingDept.value = false
  }
}

function requestDeleteDept(dept: DeptResponse) {
  if (dept.userCount > 0 || dept.kbCount > 0) return
  deletingDept.value = dept
}

async function handleDeleteDept() {
  if (!deletingDept.value) return
  confirmDeletingDept.value = true
  try {
    const name = deletingDept.value.name
    await adminApi.deleteDept(deletingDept.value.id)
    toast.success(`已删除部门「${name}」`)
    deletingDept.value = null
    await refreshAll()
  } catch (err) {
    showError(err, '删除部门失败')
  } finally {
    confirmDeletingDept.value = false
  }
}

onMounted(() => {
  refreshAll()
})
</script>

<template>
  <div class="flex h-full flex-col overflow-hidden bg-[#F7F8FA]">
    <!-- Top Header -->
    <header class="border-b border-[#E5E7EB] bg-white px-6 pt-4">
      <div class="flex items-center justify-between gap-4 pb-4">
        <div>
          <div class="flex items-center gap-2">
            <Users class="h-4 w-4 text-[#4F46E5]" />
            <h1 class="text-base font-semibold text-slate-900">组织与账号</h1>
            <span
              class="rounded border border-indigo-200 bg-indigo-50 px-1.5 py-0.5 font-mono text-[10px] font-medium text-indigo-700"
            >
              ADMIN ONLY
            </span>
          </div>
          <p class="mt-0.5 text-xs text-slate-500">
            管理企业部门结构、用户账号角色、启用状态与密码重置
          </p>
        </div>

        <div class="flex items-center gap-2">
          <button
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg border border-[#E5E7EB] bg-white px-3 py-1.5 text-xs font-medium text-slate-700 transition hover:bg-slate-50"
            @click="refreshAll"
          >
            <RefreshCw :class="['h-3.5 w-3.5', (loadingUsers || loadingDepts) && 'animate-spin']" />
            <span>刷新</span>
          </button>

          <button
            v-if="activeTab === 'users'"
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-3.5 py-1.5 text-xs font-medium text-white transition hover:bg-[#4338CA]"
            @click="openCreateUserModal"
          >
            <Plus class="h-3.5 w-3.5" />
            <span>新建账号</span>
          </button>

          <button
            v-else
            type="button"
            class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-3.5 py-1.5 text-xs font-medium text-white transition hover:bg-[#4338CA]"
            @click="openCreateDeptModal"
          >
            <Plus class="h-3.5 w-3.5" />
            <span>新建部门</span>
          </button>
        </div>
      </div>

      <!-- Tabs -->
      <div class="flex items-center gap-6">
        <button
          type="button"
          :class="[
            'inline-flex items-center gap-2 border-b-2 pb-2.5 text-sm font-medium transition',
            activeTab === 'users'
              ? 'border-[#4F46E5] text-[#4F46E5]'
              : 'border-transparent text-slate-500 hover:text-slate-800',
          ]"
          @click="activeTab = 'users'"
        >
          <Users class="h-4 w-4" />
          <span>账号管理</span>
          <span class="rounded-full bg-slate-100 px-2 py-0.5 font-mono text-[11px] text-slate-600">
            {{ users.length }}
          </span>
        </button>

        <button
          type="button"
          :class="[
            'inline-flex items-center gap-2 border-b-2 pb-2.5 text-sm font-medium transition',
            activeTab === 'depts'
              ? 'border-[#4F46E5] text-[#4F46E5]'
              : 'border-transparent text-slate-500 hover:text-slate-800',
          ]"
          @click="activeTab = 'depts'"
        >
          <Building2 class="h-4 w-4" />
          <span>部门管理</span>
          <span class="rounded-full bg-slate-100 px-2 py-0.5 font-mono text-[11px] text-slate-600">
            {{ depts.length }}
          </span>
        </button>
      </div>
    </header>

    <!-- Content -->
    <div class="flex-1 overflow-y-auto p-6">
      <!-- Tab 1: Users -->
      <div
        v-if="activeTab === 'users'"
        class="overflow-hidden rounded-2xl border border-[#E5E7EB] bg-white"
      >
        <div v-if="loadingUsers && users.length === 0" class="space-y-3 p-5">
          <div v-for="n in 4" :key="n" class="h-12 animate-pulse rounded-lg bg-slate-100" />
        </div>

        <div v-else-if="users.length === 0" class="px-6 py-14 text-center">
          <Users class="mx-auto mb-2.5 h-9 w-9 text-slate-300" />
          <p class="text-sm font-medium text-slate-700">暂无用户账号</p>
          <p class="mt-1 text-xs text-slate-400">点击右上角「新建账号」添加团队成员</p>
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full border-collapse text-left text-sm">
            <thead>
              <tr class="border-b border-[#E5E7EB] bg-[#F7F8FA]/80 text-xs font-medium text-slate-500">
                <th class="px-5 py-3">用户名</th>
                <th class="px-4 py-3">角色</th>
                <th class="px-4 py-3">所属部门</th>
                <th class="px-4 py-3">状态</th>
                <th class="px-4 py-3">创建时间</th>
                <th class="px-5 py-3 text-right">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[#E5E7EB]">
              <tr
                v-for="row in users"
                :key="row.id"
                class="transition hover:bg-slate-50/70"
              >
                <td class="whitespace-nowrap px-5 py-3.5">
                  <div class="flex items-center gap-2.5">
                    <div
                      class="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-indigo-50 font-mono text-xs font-semibold text-[#4F46E5]"
                    >
                      {{ row.username.slice(0, 1).toUpperCase() }}
                    </div>
                    <div>
                      <div class="flex items-center gap-2">
                        <span class="font-medium text-slate-800">{{ row.username }}</span>
                        <span
                          v-if="row.id === auth.user.value?.userId"
                          class="rounded bg-indigo-50 px-1.5 py-0.5 text-[10px] font-medium text-[#4F46E5]"
                        >
                          当前账号
                        </span>
                      </div>
                      <div class="font-mono text-[11px] text-slate-400">UID:{{ row.id }}</div>
                    </div>
                  </div>
                </td>

                <td class="whitespace-nowrap px-4 py-3.5">
                  <span
                    :class="[
                      'rounded border px-2 py-0.5 font-mono text-[11px] font-medium',
                      roleBadgeClass[row.role],
                    ]"
                  >
                    {{ row.role }}
                  </span>
                </td>

                <td class="whitespace-nowrap px-4 py-3.5 text-xs text-slate-700">
                  {{ row.deptName || '未分配' }}
                </td>

                <td class="whitespace-nowrap px-4 py-3.5">
                  <span
                    v-if="row.enabled"
                    class="inline-flex items-center gap-1.5 rounded-full border border-emerald-200 bg-emerald-50 px-2.5 py-0.5 text-xs font-medium text-emerald-700"
                  >
                    <span class="h-1.5 w-1.5 rounded-full bg-emerald-500" />
                    启用
                  </span>
                  <span
                    v-else
                    class="inline-flex items-center gap-1.5 rounded-full border border-rose-200 bg-rose-50 px-2.5 py-0.5 text-xs font-medium text-rose-700"
                  >
                    <span class="h-1.5 w-1.5 rounded-full bg-rose-500" />
                    禁用
                  </span>
                </td>

                <td
                  class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-500"
                  :title="formatDateTime(row.createdAt)"
                >
                  {{ formatShortTime(row.createdAt) }}
                </td>

                <td class="whitespace-nowrap px-5 py-3.5 text-right">
                  <div class="inline-flex items-center gap-1.5">
                    <button
                      type="button"
                      class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1 text-xs font-medium text-slate-600 transition hover:border-indigo-200 hover:bg-indigo-50 hover:text-[#4F46E5]"
                      @click="openEditUserModal(row)"
                    >
                      <Pencil class="h-3 w-3" />
                      <span>编辑</span>
                    </button>
                    <button
                      type="button"
                      class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1 text-xs font-medium text-slate-600 transition hover:border-amber-200 hover:bg-amber-50 hover:text-amber-700"
                      @click="openResetPasswordModal(row)"
                    >
                      <KeyRound class="h-3 w-3" />
                      <span>重置密码</span>
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Tab 2: Depts -->
      <div v-else class="overflow-hidden rounded-2xl border border-[#E5E7EB] bg-white">
        <div v-if="loadingDepts && depts.length === 0" class="space-y-3 p-5">
          <div v-for="n in 3" :key="n" class="h-12 animate-pulse rounded-lg bg-slate-100" />
        </div>

        <div v-else-if="depts.length === 0" class="px-6 py-14 text-center">
          <Building2 class="mx-auto mb-2.5 h-9 w-9 text-slate-300" />
          <p class="text-sm font-medium text-slate-700">暂无部门</p>
          <p class="mt-1 text-xs text-slate-400">点击右上角「新建部门」维护组织架构</p>
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full border-collapse text-left text-sm">
            <thead>
              <tr class="border-b border-[#E5E7EB] bg-[#F7F8FA]/80 text-xs font-medium text-slate-500">
                <th class="px-5 py-3">部门名称</th>
                <th class="px-4 py-3">关联用户数</th>
                <th class="px-4 py-3">关联知识库数</th>
                <th class="px-4 py-3">创建时间</th>
                <th class="px-5 py-3 text-right">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[#E5E7EB]">
              <tr
                v-for="dept in depts"
                :key="dept.id"
                class="transition hover:bg-slate-50/70"
              >
                <td class="whitespace-nowrap px-5 py-3.5">
                  <div class="flex items-center gap-2.5">
                    <div
                      class="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-slate-100 text-slate-600"
                    >
                      <Building2 class="h-3.5 w-3.5" />
                    </div>
                    <div>
                      <div class="font-medium text-slate-800">{{ dept.name }}</div>
                      <div class="font-mono text-[11px] text-slate-400">DEPT #{{ dept.id }}</div>
                    </div>
                  </div>
                </td>

                <td class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-700">
                  {{ dept.userCount }}
                </td>

                <td class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-700">
                  {{ dept.kbCount }}
                </td>

                <td
                  class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-500"
                  :title="formatDateTime(dept.createdAt)"
                >
                  {{ formatShortTime(dept.createdAt) }}
                </td>

                <td class="whitespace-nowrap px-5 py-3.5 text-right">
                  <div class="inline-flex items-center gap-1.5">
                    <button
                      type="button"
                      class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1 text-xs font-medium text-slate-600 transition hover:border-indigo-200 hover:bg-indigo-50 hover:text-[#4F46E5]"
                      @click="openRenameDeptModal(dept)"
                    >
                      <Pencil class="h-3 w-3" />
                      <span>重命名</span>
                    </button>
                    <button
                      type="button"
                      :disabled="dept.userCount > 0 || dept.kbCount > 0"
                      :title="
                        dept.userCount > 0 || dept.kbCount > 0
                          ? '仍有关联用户或知识库，无法删除'
                          : '删除该空部门'
                      "
                      :class="[
                        'inline-flex items-center gap-1 rounded-lg border px-2.5 py-1 text-xs font-medium transition',
                        dept.userCount > 0 || dept.kbCount > 0
                          ? 'cursor-not-allowed border-[#E5E7EB] bg-slate-50 text-slate-300'
                          : 'border-[#E5E7EB] bg-white text-slate-600 hover:border-rose-200 hover:bg-rose-50 hover:text-rose-600',
                      ]"
                      @click="requestDeleteDept(dept)"
                    >
                      <Trash2 class="h-3 w-3" />
                      <span>删除</span>
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- Create User Modal -->
    <div
      v-if="showCreateUserModal"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="showCreateUserModal = false"
    >
      <div class="w-full max-w-md rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <div class="mb-4 flex items-center justify-between">
          <h3 class="text-base font-semibold text-slate-900">新建账号</h3>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="showCreateUserModal = false"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <form class="space-y-4" @submit.prevent="handleCreateUser">
          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">用户名（3~64 字符）*</label>
            <input
              v-model="createUserForm.username"
              type="text"
              minlength="3"
              maxlength="64"
              placeholder="例如：alice_dev"
              class="w-full rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">初始密码（至少 6 位）*</label>
            <input
              v-model="createUserForm.password"
              type="password"
              minlength="6"
              autocomplete="new-password"
              placeholder="输入初始登录密码"
              class="w-full rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div class="grid grid-cols-2 gap-3">
            <div>
              <label class="mb-1.5 block text-xs font-medium text-slate-700">角色 *</label>
              <select
                v-model="createUserForm.role"
                class="w-full rounded-lg border border-[#E5E7EB] bg-white px-3 py-2 text-sm outline-none focus:border-[#4F46E5]"
              >
                <option value="USER">USER（普通成员）</option>
                <option value="EDITOR">EDITOR（部门编辑）</option>
                <option value="ADMIN">ADMIN（管理员）</option>
              </select>
            </div>

            <div>
              <label class="mb-1.5 block text-xs font-medium text-slate-700">所属部门 *</label>
              <select
                v-model="createUserForm.deptId"
                class="w-full rounded-lg border border-[#E5E7EB] bg-white px-3 py-2 text-sm outline-none focus:border-[#4F46E5]"
              >
                <option v-if="depts.length === 0" :value="null" disabled>暂无可用部门</option>
                <option v-for="dept in depts" :key="dept.id" :value="dept.id">
                  {{ dept.name }}
                </option>
              </select>
            </div>
          </div>

          <div class="flex justify-end gap-2 pt-2">
            <button
              type="button"
              class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
              @click="showCreateUserModal = false"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="creatingUser"
              class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white hover:bg-[#4338CA] disabled:opacity-60"
            >
              <Loader2 v-if="creatingUser" class="h-3.5 w-3.5 animate-spin" />
              <span>创建账号</span>
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Edit User Modal -->
    <div
      v-if="editingUser"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="editingUser = null"
    >
      <div class="w-full max-w-md rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <div class="mb-4 flex items-center justify-between">
          <div>
            <h3 class="text-base font-semibold text-slate-900">编辑账号</h3>
            <p class="mt-0.5 font-mono text-xs text-slate-500">
              {{ editingUser.username }} · UID:{{ editingUser.id }}
            </p>
          </div>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="editingUser = null"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <div
          v-if="isEditingSelf"
          class="mb-4 flex items-start gap-2 rounded-xl border border-amber-200 bg-amber-50/80 px-3.5 py-2.5 text-xs text-amber-800"
        >
          <ShieldAlert class="mt-0.5 h-4 w-4 shrink-0 text-amber-600" />
          <span>当前为登录管理员本人账号，为防止权限锁死，已禁用角色降级与停用开关。</span>
        </div>

        <form class="space-y-4" @submit.prevent="handleUpdateUser">
          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">角色</label>
            <select
              v-model="editUserForm.role"
              :disabled="isEditingSelf"
              class="w-full rounded-lg border border-[#E5E7EB] bg-white px-3 py-2 text-sm outline-none focus:border-[#4F46E5] disabled:cursor-not-allowed disabled:bg-slate-100 disabled:text-slate-400"
            >
              <option value="USER">USER（普通成员）</option>
              <option value="EDITOR">EDITOR（部门编辑）</option>
              <option value="ADMIN">ADMIN（管理员）</option>
            </select>
          </div>

          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">所属部门</label>
            <select
              v-model="editUserForm.deptId"
              class="w-full rounded-lg border border-[#E5E7EB] bg-white px-3 py-2 text-sm outline-none focus:border-[#4F46E5]"
            >
              <option v-for="dept in depts" :key="dept.id" :value="dept.id">
                {{ dept.name }}
              </option>
            </select>
          </div>

          <div
            class="flex items-center justify-between rounded-xl border border-[#E5E7EB] bg-[#F7F8FA]/80 px-3.5 py-3"
          >
            <div>
              <div class="text-xs font-medium text-slate-800">账号启用状态</div>
              <div class="mt-0.5 text-[11px] text-slate-500">
                禁用后该用户将无法登录及访问接口
              </div>
            </div>
            <button
              type="button"
              role="switch"
              :aria-checked="editUserForm.enabled"
              :disabled="isEditingSelf"
              :class="[
                'relative inline-flex h-6 w-11 shrink-0 items-center rounded-full transition',
                editUserForm.enabled ? 'bg-[#4F46E5]' : 'bg-slate-300',
                isEditingSelf ? 'cursor-not-allowed opacity-50' : 'cursor-pointer',
              ]"
              @click="!isEditingSelf && (editUserForm.enabled = !editUserForm.enabled)"
            >
              <span
                :class="[
                  'inline-block h-4 w-4 transform rounded-full bg-white shadow transition',
                  editUserForm.enabled ? 'translate-x-6' : 'translate-x-1',
                ]"
              />
            </button>
          </div>

          <div class="flex justify-end gap-2 pt-2">
            <button
              type="button"
              class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
              @click="editingUser = null"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="updatingUser"
              class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white hover:bg-[#4338CA] disabled:opacity-60"
            >
              <Loader2 v-if="updatingUser" class="h-3.5 w-3.5 animate-spin" />
              <span>保存更改</span>
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Reset Password Modal -->
    <div
      v-if="resettingUser"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="closeResetPasswordModal"
    >
      <div class="w-full max-w-sm rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <div class="mb-4 flex items-center justify-between">
          <div>
            <h3 class="text-base font-semibold text-slate-900">重置密码</h3>
            <p class="mt-0.5 font-mono text-xs text-slate-500">{{ resettingUser.username }}</p>
          </div>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="closeResetPasswordModal"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <form class="space-y-4" @submit.prevent="handleResetPassword">
          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">新密码（至少 6 位）*</label>
            <input
              v-model="newPassword"
              type="password"
              minlength="6"
              autocomplete="new-password"
              placeholder="输入新密码"
              class="w-full rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div class="flex justify-end gap-2 pt-2">
            <button
              type="button"
              class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
              @click="closeResetPasswordModal"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="resettingPassword"
              class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white hover:bg-[#4338CA] disabled:opacity-60"
            >
              <Loader2 v-if="resettingPassword" class="h-3.5 w-3.5 animate-spin" />
              <span>确认重置</span>
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Create / Rename Dept Modal -->
    <div
      v-if="showDeptModal"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="showDeptModal = false"
    >
      <div class="w-full max-w-sm rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <div class="mb-4 flex items-center justify-between">
          <h3 class="text-base font-semibold text-slate-900">
            {{ editingDept ? '重命名部门' : '新建部门' }}
          </h3>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="showDeptModal = false"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <form class="space-y-4" @submit.prevent="handleSaveDept">
          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">部门名称（≤64 字符）*</label>
            <input
              v-model="deptNameInput"
              type="text"
              maxlength="64"
              placeholder="例如：架构研发部"
              class="w-full rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div class="flex justify-end gap-2 pt-2">
            <button
              type="button"
              class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
              @click="showDeptModal = false"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="savingDept"
              class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white hover:bg-[#4338CA] disabled:opacity-60"
            >
              <Loader2 v-if="savingDept" class="h-3.5 w-3.5 animate-spin" />
              <span>{{ editingDept ? '保存' : '创建部门' }}</span>
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Confirm Delete Dept Modal -->
    <div
      v-if="deletingDept"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="deletingDept = null"
    >
      <div class="w-full max-w-sm rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <h3 class="text-base font-semibold text-slate-900">删除部门</h3>
        <p class="mt-2 text-sm leading-6 text-slate-600">
          确定要删除空部门「{{ deletingDept.name }}」吗？该操作不可恢复。
        </p>
        <div class="mt-5 flex justify-end gap-2">
          <button
            type="button"
            :disabled="confirmDeletingDept"
            class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
            @click="deletingDept = null"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="confirmDeletingDept"
            class="inline-flex items-center gap-1.5 rounded-lg bg-rose-600 px-4 py-2 text-xs font-medium text-white hover:bg-rose-700 disabled:opacity-60"
            @click="handleDeleteDept"
          >
            <Loader2 v-if="confirmDeletingDept" class="h-3.5 w-3.5 animate-spin" />
            <span>确认删除</span>
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
