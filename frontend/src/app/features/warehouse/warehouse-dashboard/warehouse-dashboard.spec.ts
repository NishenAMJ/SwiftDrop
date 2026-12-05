import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { of, throwError } from 'rxjs';

import { WarehouseDashboardData } from '../warehouse.models';
import { WarehouseService } from '../warehouse.service';
import { WarehouseDashboard } from './warehouse-dashboard';

const dashboard: WarehouseDashboardData = {
  warehouse: {
    id: 'warehouse-1',
    code: 'CMB-01',
    name: 'Colombo Central',
    addressLine1: 'Operations Road',
    addressLine2: null,
    city: 'Colombo',
    district: 'Colombo',
    postalCode: null,
    contactName: 'Operations lead',
    contactPhone: '0110000000',
    contactEmail: null,
    status: 'ACTIVE',
    createdAt: '2026-11-01T08:00:00Z',
    updatedAt: '2026-11-01T08:00:00Z',
  },
  arrivedParcels: 4,
  sortedParcels: 7,
  parcelsInTransfer: 2,
  incomingTransfers: 1,
  outgoingTransfers: 3,
  totalSortingRecords: 18,
  recentParcels: [],
  recentIncomingTransfers: [],
  recentOutgoingTransfers: [],
};

describe('WarehouseDashboard', () => {
  let fixture: ComponentFixture<WarehouseDashboard>;
  let warehouseService: { list: ReturnType<typeof vi.fn>; dashboard: ReturnType<typeof vi.fn> };

  async function createPage(): Promise<HTMLElement> {
    fixture = TestBed.createComponent(WarehouseDashboard);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  beforeEach(() => {
    warehouseService = {
      list: vi.fn().mockReturnValue(of({ content: [dashboard.warehouse], totalElements: 1 })),
      dashboard: vi.fn().mockReturnValue(of(dashboard)),
    };

    TestBed.configureTestingModule({
      imports: [WarehouseDashboard],
      providers: [provideRouter([]), { provide: WarehouseService, useValue: warehouseService }],
    });
  });

  it('shows the selected warehouse metrics and empty activity states', async () => {
    const page = await createPage();

    expect(page.querySelector('h1')?.textContent).toContain('Warehouse dashboard');
    expect(page.textContent).toContain('Colombo Central');
    expect(page.textContent).toContain('Awaiting sorting');
    expect(page.textContent).toContain('No parcel activity has been recorded');
    expect(page.querySelector('a[href="/warehouse/intake"]')?.textContent).toContain(
      'Record arrival',
    );
    expect([...page.querySelectorAll('a[href="/warehouse/sorting"]')].map((link) => link.textContent).join(' ')).toContain(
      'Sort parcel',
    );
    expect([...page.querySelectorAll('a[href="/warehouse/transfers"]')].map((link) => link.textContent).join(' ')).toContain(
      'Manage transfers',
    );
    expect(warehouseService.dashboard).toHaveBeenCalledWith('warehouse-1');
  });

  it('shows the next action for recently arrived and sorted parcels', async () => {
    warehouseService.dashboard.mockReturnValue(of({
      ...dashboard,
      recentParcels: [
        { id: 'arrival-1', parcelReference: 'SWD-ARRIVED', warehouseId: 'warehouse-1',
          warehouseCode: 'CMB-01', state: 'ARRIVED', arrivedAt: '2026-11-01T08:00:00Z',
          notes: null, updatedAt: '2026-11-01T08:00:00Z' },
        { id: 'sorted-1', parcelReference: 'SWD-SORTED', warehouseId: 'warehouse-1',
          warehouseCode: 'CMB-01', state: 'SORTED', arrivedAt: '2026-11-01T08:00:00Z',
          notes: null, updatedAt: '2026-11-01T08:00:00Z' },
      ],
    }));
    const page = await createPage();
    const rows = [...page.querySelectorAll('.warehouse-next-tasks__list li')];

    expect(rows).toHaveLength(2);
    expect(rows[0].textContent).toContain('SWD-ARRIVED');
    expect(rows[0].querySelector('a')?.getAttribute('href')).toBe('/warehouse/sorting');
    expect(rows[1].textContent).toContain('SWD-SORTED');
    expect(rows[1].querySelector('a')?.getAttribute('href')).toBe('/warehouse/transfers');
  });

  it('shows a safe retry message when warehouses cannot be loaded', async () => {
    warehouseService.list.mockReturnValueOnce(
      throwError(() => new Error('private server exception')),
    );
    const page = await createPage();

    expect(page.querySelector('[role="alert"]')?.textContent).toContain(
      'We could not load the warehouses',
    );
    expect(page.textContent).not.toContain('private server exception');
  });
});
