/** Shapes from contracts/openapi/identity-merchant-service.yaml. */

import { ApplicationStatus } from '../../shared/models/application';

export type Role = 'CUSTOMER' | 'MERCHANT' | 'COURIER' | 'DISPATCHER';

export const ROLE_LABELS: Record<Role, string> = {
  CUSTOMER: 'Customer',
  MERCHANT: 'Merchant',
  COURIER: 'Courier',
  DISPATCHER: 'Dispatcher',
};

/**
 * What a person chooses when signing up. Choosing never grants a role: MERCHANT and COURIER are
 * only added once a dispatcher approves the application.
 */
export type AccountType = 'CUSTOMER' | 'MERCHANT' | 'COURIER';

export interface AuthUser {
  id: string;
  email: string;
  fullName: string;
  phoneNumber?: string;
  roles: Role[];
  status: 'ACTIVE' | 'SUSPENDED';
  authProviders: ('PASSWORD' | 'GOOGLE')[];
  mustChangePassword: boolean;
  merchantId?: string;
  createdAt: string;
  /** Absent if the user never applied. The role is only held while APPROVED. */
  merchantApplicationStatus?: ApplicationStatus;
  courierApplicationStatus?: ApplicationStatus;
  /** False only for a new Google user who hasn't chosen Customer, Merchant or Courier yet. */
  accountTypeChosen?: boolean;
  /**
   * The one role this session acts as (role-limited tokens). Set by the app from the token
   * response, not by identity's user object. `roles` lists every role the account holds.
   */
  activeRole?: Role;
}

export interface TokenResponse {
  accessToken: string;
  tokenType: 'Bearer';
  expiresIn: number;
  user?: AuthUser;
  /** The one role the access token carries. */
  activeRole?: Role;
}

export interface LoginRequest {
  email: string;
  password: string;
}

export interface RegisterRequest {
  email: string;
  password: string;
  fullName: string;
  phoneNumber?: string;
}

export interface ChangePasswordRequest {
  /** Omitted when a Google-only account sets its first password. */
  currentPassword?: string;
  newPassword: string;
}

/** One page of a list (contracts/README.md, "Paging"). */
export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** RFC 9457 Problem Details with SwiftDrop's code and field errors. */
export interface Problem {
  code?: string;
  detail?: string;
  errors?: { field: string; message: string }[];
}
