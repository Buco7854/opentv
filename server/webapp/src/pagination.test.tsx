import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import type { ListingPage } from './api';
import { Pager } from './components/Primitives';
import { useServerPaged } from './hooks';

afterEach(cleanup);

it('retains the selected page while its server response is pending', async () => {
  const page = (offset: number, items: string[]): ListingPage<string> =>
    ({ items, offset, limit: 50, total: 70 });
  let finishSecondPage!: (response: ListingPage<string>) => void;
  const secondPage = new Promise<ListingPage<string>>((resolve) => { finishSecondPage = resolve; });
  const load = vi.fn((offset: number) => offset === 0
    ? Promise.resolve(page(0, ['First page item']))
    : secondPage);
  function Listing() {
    const listing = useServerPaged(load, 'movies');
    return <>
      <p>{listing.loading ? 'Loading page' : listing.pageItems.join(', ')}</p>
      <Pager {...listing} onPage={listing.setPage} />
    </>;
  }
  render(<Listing />);
  fireEvent.click(await screen.findByRole('button', { name: 'Next page' }));
  expect(screen.getByText('Loading page')).toBeTruthy();
  await waitFor(() => expect(load.mock.calls).toEqual([
    [0, 50, expect.objectContaining({ aborted: true })],
    [50, 50, expect.objectContaining({ aborted: false })],
  ]));
  await act(async () => finishSecondPage(page(50, ['Second page item'])));
  expect(await screen.findByText('Second page item')).toBeTruthy();
  expect(screen.getByText('Page 2 of 2')).toBeTruthy();
});
