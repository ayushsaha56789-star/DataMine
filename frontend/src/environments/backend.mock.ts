import { HttpInterceptorFn } from '@angular/common/http';
import { mockBackend } from '../app/mock/mock-backend';

// Demo mode: the fake backend answers every /api call inside the browser.
export const backendInterceptors: HttpInterceptorFn[] = [mockBackend];
