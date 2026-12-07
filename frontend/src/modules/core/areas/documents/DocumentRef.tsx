import { Button } from 'antd';
import { PaperClipOutlined } from '@ant-design/icons';
import type { UUID } from '@/shared/api';
import { UnknownRef, useFeedback } from '@/shared/components';
import { useDocument, useDownloadLink } from './queries';

/** A stored document shown by its title, opened on click through a short-lived link; never its id. */
export function DocumentRef({ id }: { id: UUID | null | undefined }) {
  const doc = useDocument(id);
  const link = useDownloadLink();
  const fb = useFeedback();
  if (!id) return null;
  if (doc.isPending && doc.fetchStatus !== 'idle') return null;
  if (!doc.data) return <UnknownRef />;
  const open = async () => {
    try {
      const l = await link.mutateAsync({ documentId: id });
      window.open(l.url, '_blank', 'noopener');
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <Button type="link" size="small" icon={<PaperClipOutlined />} loading={link.isPending} onClick={() => void open()} style={{ padding: 0 }}>
      {doc.data.title}
    </Button>
  );
}
