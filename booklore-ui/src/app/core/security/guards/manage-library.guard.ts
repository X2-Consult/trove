import {permissionGuard} from './permission.guard';

/** Admins and users who can manage libraries. */
export const ManageLibraryGuard = permissionGuard(permissions => permissions.admin || permissions.canManageLibrary);
