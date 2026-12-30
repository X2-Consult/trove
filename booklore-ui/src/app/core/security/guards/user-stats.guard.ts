import {permissionGuard} from './permission.guard';

/** Reading statistics: admins and users who can view them. */
export const UserStatsGuard = permissionGuard(permissions => permissions.admin || permissions.canAccessUserStats);
