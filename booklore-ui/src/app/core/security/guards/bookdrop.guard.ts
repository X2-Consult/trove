import {permissionGuard} from './permission.guard';

/** Bookdrop: admins and users who can access the bookdrop. */
export const BookdropGuard = permissionGuard(permissions => permissions.admin || permissions.canAccessBookdrop);
